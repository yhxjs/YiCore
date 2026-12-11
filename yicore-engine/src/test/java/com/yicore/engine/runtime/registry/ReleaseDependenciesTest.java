/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.engine.flow.FieldBindingComponent;
import com.yicore.engine.flow.FlowOutputComponent;
import com.yicore.runtime.compile.*;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.ir.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ReleaseDependenciesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Object> schema = Map.of("type", "object");
    private final Map<String, List<String>> manifests = new HashMap<>();
    private ReleaseDependencies releases;
    private CompiledChain plain;
    private CompiledChain caller;
    private CompiledChain child;
    private boolean enabled = true;
    private boolean available = true;

    @BeforeEach
    void setUp() throws Exception {
        var jdbc = mock(JdbcTemplate.class, call -> {
            String sql = call.getArgument(0);
            if (call.getMethod().getName().equals("queryForObject")) {
                return sql.contains("yc_component_version") ? (available ? 1L : 0L) : (enabled ? 1L : 0L);
            }
            if (sql.startsWith("SELECT d.tenant_id")) return List.of(1L);
            if (sql.contains("yc_flow_version")) return manifests.getOrDefault("root", List.of());
            if (sql.contains("yc_component_version")) return manifests.getOrDefault("component", List.of());
            throw new AssertionError("Unexpected query: " + sql);
        });
        releases = new ReleaseDependencies(mock(PublishedArtifactLoader.class), jdbc, mock(ScriptWorkerIdentity.class));
        var registry = new MutableComponentRegistry();
        var bindings = new FieldBindingComponent();
        registry.register(bindings);
        registry.register(new FlowOutputComponent(bindings));
        var implementation = document("component_1", node("private", "fieldMap", Map.of("schema", schema,
                "bindings", Map.of("name", Map.of("kind", "CONSTANT", "value", " x ",
                        "steps", List.of(Map.of("function", "TRIM", "version", 1)))))));
        var compiler = new DefaultRuntimeCompiler(registry, (code, version) -> new ComponentDefinition(
                new ComponentInvocation(code, version, new FieldSchema(schema), new FieldSchema(schema)), implementation));
        child = compiler.compile(implementation);
        plain = compiler.compile(document("flow", node("root", "fieldMap", Map.of("schema", schema, "bindings", Map.of()))));
        caller = compiler.compile(document("caller", Map.of("id", "root", "type", "THEN", "children", List.of(
                Map.of("id", "call", "type", "COMPONENT_REF", "componentRef", Map.of("code", "greeting", "version", "1")),
                node("public", "flowOutput", Map.of("schema", schema, "bindings", Map.of()))))));
        rootManifest(plain);
        manifests.put("component", List.of(json.writeValueAsString(releases.describe(child))));
    }

    @Test
    void acceptsCurrentManifestsInAnyEntryOrderAndComponentImplementationHashes() throws Exception {
        var entries = new ArrayList<>(releases.describe(caller));
        Collections.reverse(entries);
        assertTrue(entries.stream().anyMatch(e -> "COMPONENT".equals(e.get("kind"))
                && e.containsKey("implementationHash") && !e.containsKey("hash")));
        manifests.put("root", List.of(json.writeValueAsString(entries)));
        assertDoesNotThrow(() -> releases.requireExecutable(caller));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "null", "[]", "{}", "1", "\"old\"", "[null]", "[{}]", "["})
    void rejectsAbsentOrInvalidRootManifest(String manifest) {
        manifests.put("root", Collections.singletonList(manifest));
        assertConflict(() -> releases.requireExecutable(plain));
    }

    @Test
    void requiresExactlyOneRootManifest() throws Exception {
        manifests.remove("root");
        assertConflict(() -> releases.requireExecutable(plain));
        String manifest = json.writeValueAsString(releases.describe(plain));
        manifests.put("root", List.of(manifest, manifest));
        assertConflict(() -> releases.requireExecutable(plain));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLUGIN", "RUNTIME", "TRANSFORM", "COMPONENT", "CHAIN", "ARTIFACT", "BUILD"})
    void rejectsMissingDependencyEntries(String kind) throws Exception {
        var entries = new ArrayList<>(releases.describe(caller));
        assertTrue(entries.removeIf(e -> kind.equals(e.get("kind"))));
        manifests.put("root", List.of(json.writeValueAsString(entries)));
        assertConflict(() -> releases.requireExecutable(caller));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLUGIN", "RUNTIME", "TRANSFORM", "COMPONENT", "CHAIN", "ARTIFACT", "BUILD"})
    void rejectsMissingAndChangedDependencyHashes(String kind) throws Exception {
        var entries = new ArrayList<>(releases.describe(caller));
        int index = java.util.stream.IntStream.range(0, entries.size())
                .filter(i -> kind.equals(entries.get(i).get("kind"))).findFirst().orElseThrow();
        var changed = new HashMap<>(entries.get(index));
        String field = kind.equals("COMPONENT") ? "implementationHash" : "hash";
        assertNotNull(changed.remove(field));
        entries.set(index, changed);
        manifests.put("root", List.of(json.writeValueAsString(entries)));
        assertConflict(() -> releases.requireExecutable(caller));
        changed.put(field, "different-build");
        manifests.put("root", List.of(json.writeValueAsString(entries)));
        assertConflict(() -> releases.requireExecutable(caller));
    }

    @Test
    void rejectsRepeatedEntriesAndTrailingJson() throws Exception {
        var entries = new ArrayList<>(releases.describe(plain));
        entries.add(entries.getFirst());
        manifests.put("root", List.of(json.writeValueAsString(entries)));
        assertConflict(() -> releases.requireExecutable(plain));
        manifests.put("root", List.of(json.writeValueAsString(releases.describe(plain)) + " []"));
        assertConflict(() -> releases.requireExecutable(plain));
    }

    @Test
    void requiresEachPinnedComponentManifestEvenWhenRootManifestIsCurrent() throws Exception {
        rootManifest(caller);
        for (List<String> missing : List.of(List.<String>of(), Collections.<String>singletonList(null), List.of("[]"))) {
            manifests.put("component", missing);
            assertConflict(() -> releases.requireExecutable(caller));
            assertConflict(() -> releases.requireDraftDependencies(caller, 1));
            assertConflict(() -> releases.requireComponentDependencies(caller, 1));
        }
    }

    @Test
    void draftAndComponentCallsDoNotRequireAStoredRootManifest() {
        manifests.put("root", List.of("obsolete"));
        assertDoesNotThrow(() -> releases.requireDraftDependencies(plain, 1));
        assertDoesNotThrow(() -> releases.requireDraftDependencies(caller, 1));
        assertDoesNotThrow(() -> releases.requireComponentDependencies(caller, 1));
    }

    @Test
    void componentManifestMustDescribeItsOwnImplementationClosure() throws Exception {
        rootManifest(caller);
        manifests.put("component", List.of(json.writeValueAsString(releases.describe(caller))));
        assertConflict(() -> releases.requireExecutable(caller));
        assertConflict(() -> releases.requireComponentDependencies(caller, 1));
    }

    @Test
    void stillRejectsDisabledTenantsAndUnavailableComponentVersions() throws Exception {
        enabled = false;
        assertEquals(403, assertThrows(BizException.class, () -> releases.requireExecutable(plain)).getCode());
        enabled = true;
        rootManifest(caller);
        available = false;
        assertConflict(() -> releases.requireExecutable(caller));
    }

    private void rootManifest(CompiledChain chain) throws Exception {
        manifests.put("root", List.of(json.writeValueAsString(releases.describe(chain))));
    }

    private static void assertConflict(org.junit.jupiter.api.function.Executable action) {
        assertEquals(409, assertThrows(BizException.class, action).getCode());
    }

    private Map<String, Object> node(String id, String component, Map<String, Object> config) {
        return Map.of("id", id, "type", "COMPONENT", "component", component, "config", config);
    }

    private IrDocument document(String code, Map<String, Object> root) {
        return new IrDocument("1.1", new ChainDefinition(code, code, "1", json.convertValue(root, NodeDefinition.class), List.of()),
                ExecutionLimits.defaults(), UiMetadata.empty());
    }
}
