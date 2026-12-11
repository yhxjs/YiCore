/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class FlowDocumentCompilerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MutableComponentRegistry registry = registry();
    private final DefaultRuntimeCompiler runtimeCompiler = new DefaultRuntimeCompiler(registry, (code, version) -> null);
    private final FlowDocumentCompiler compiler = new FlowDocumentCompiler(json, mock(ComponentArtifactRepository.class), mock(ResourceAccessService.class), runtimeCompiler, mock(com.yicore.engine.dataaccess.DataOperationRepository.class));
    private static final Map<String, Object> TEXT = Map.of("type", "string");
    private static final Map<String, Object> SCHEMA = Map.of("type", "object", "properties", Map.of("name", TEXT), "required", List.of("name"));

    @Test void mapsTypedFieldsWithoutInterpretingTemplateTextAndProjectsTheOutput() {
        var doc = document(List.of(node("start", "START"),
                Map.of("id", "map", "kind", "MAP", "outputSchema", SCHEMA, "inputs", Map.of("name", Map.of("kind", "INPUT", "path", List.of("name")))),
                end("map")), List.of(edge("start", "map", null), edge("map", "end", null)));
        var compiled = compiler.compile(doc, "example", "Example", 1);
        var result = execute(compiled, Map.of("name", "${input.secret}"));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
        assertEquals(Map.of("name", "${input.secret}"), result.output());
        var runtimeOutput = new LinkedHashMap<>(result.output()); runtimeOutput.put("private", "hidden");
        assertEquals(result.output(), new com.yicore.engine.contract.OutputContractProjector().project(compiled.ir().chain().variables(), runtimeOutput));
        assertTrue(compiled.nodeMap().containsValue("map"));
        assertEquals(compiled.compiledHash(), compiler.compile(doc, "example", "Example", 1).compiledHash());
    }

    @Test void publicNullableOutputSurvivesPlatformProjectionAndMissingFieldsStayMissing() throws Exception {
        var doc = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},
                 "outputSchema":{"type":"object","properties":{"value":{"type":["string","null"]},"missing":{"type":"string"}}},
                 "nodes":[{"id":"start","kind":"START"},{"id":"end","kind":"END","inputs":{"value":{"kind":"CONSTANT","value":null}}}],
                 "edges":[{"id":"next","source":"start","target":"end"}]}
                """, FlowDocument.class);
        var compiled = compiler.compile(doc, "nullable", "Nullable", 1);
        var result = execute(compiled, Map.of());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
        var projected = new com.yicore.engine.contract.OutputContractProjector().project(compiled.ir().chain().variables(), result.output());
        assertEquals(Collections.singletonMap("value", null), projected);
    }

    @Test void conditionsChooseOnePathAndSharedStepsExecuteOnceWithoutExplicitJoins() {
        var branch = decision();
        var nodes = List.of(node("start", "START"), branch, constant("yes"), constant("no"), constant("shared"), end("shared"));
        var edges = List.of(edge("start", "decision", null), edge("decision", "yes", "TRUE"), edge("decision", "no", "FALSE"),
                edge("yes", "shared", null), edge("no", "shared", null), edge("shared", "end", null));
        var compiled = compiler.compile(document(nodes, edges), "example", "Example", 1);
        for (String value : List.of("yes", "no")) {
            var events = new ArrayList<com.yicore.runtime.trace.TraceEvent>(); var defaults = ExecutionOptions.defaults();
            var result = new TreeChainRuntime(runtimeCompiler, registry).execute(runtimeCompiler.compile(compiled.ir()), Map.of("name", value),
                    new ExecutionOptions(null, events::add, defaults.cancellationSource(), defaults.clock(), null, null));
            assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
            assertEquals(Map.of("name", "shared"), result.output());
            var maps = events.stream().filter(e -> e.type().name().equals("NODE_SUCCEEDED") && e.nodeId() != null && e.nodeId().endsWith("_map")).map(e -> compiled.nodeMap().get(e.nodeId())).toList();
            assertEquals(List.of(value, "shared"), maps);
        }
        var invalidNodes = new ArrayList<>(nodes); invalidNodes.set(nodes.size() - 1, end("yes"));
        assertEquals("BINDING_UNAVAILABLE", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> compiler.compile(document(invalidNodes, edges), "x", "X", 1)).diagnostic().code());
    }

    @Test void forwardJumpSkipsWorkAndPreviewDoesNotMarkSkippedStepsSuccessful() {
        var broken = Map.<String, Object>of("id", "parse", "kind", "MAP", "outputSchema", SCHEMA, "inputs", Map.of("name",
                Map.of("kind", "INPUT", "path", List.of("name"), "steps", List.of(Map.of("function", "TO_INTEGER", "version", 1), Map.of("function", "TO_STRING", "version", 1)))));
        // Document order and coordinates do not determine execution order.
        var nodes = List.of(end("shared"), constant("shared"), broken, node("jump", "JUMP"), decision(), node("start", "START"));
        var edges = List.of(edge("start", "decision", null), edge("decision", "jump", "TRUE"), edge("decision", "parse", "FALSE"),
                edge("jump", "shared", null), edge("parse", "shared", null), edge("shared", "end", null));
        var doc = document(nodes, edges); var compiled = compiler.compile(doc, "jumping", "Jump", 1);
        assertEquals(Map.of("name", "shared"), execute(compiled, Map.of("name", "yes")).output());
        assertEquals(ExecutionStatus.FAILED, execute(compiled, Map.of("name", "bad")).status());
        var preview = new FlowSimulation(compiler, json).run(doc, "jumping", "Jump", new FlowModels.PreviewRequest(1, "hash", Map.of("name", "yes"), Map.of()), true, Long.MAX_VALUE);
        assertTrue(preview.success(), preview.diagnostics().toString());
        assertEquals("SUCCEEDED", preview.nodeStates().get("jump"));
        assertFalse(preview.nodeStates().containsKey("parse"));
    }

    @Test void rejectsBackJumpsMissingDestinationsAndRemovedBusinessControls() {
        var nodes = List.of(node("start", "START"), decision(), node("jump", "JUMP"), end("jump"));
        var edges = List.of(edge("start", "decision", null), edge("decision", "jump", "TRUE"), edge("decision", "end", "FALSE"), edge("jump", "decision", null));
        assertEquals("CONTROL_CYCLE", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> compiler.compile(document(nodes, edges), "x", "X", 1)).diagnostic().code());
        assertEquals("NEXT_EDGE", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> compiler.compile(document(nodes, edges.subList(0, 3)), "x", "X", 1)).diagnostic().code());
        for (String kind : List.of("JOIN", "PARALLEL", "LOOP", "TRY", "COLLECTION")) {
            var old = List.of(node("start", "START"), node("removed", kind), end("removed"));
            assertEquals("NODE_KIND", assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                    () -> compiler.compile(document(old, List.of(edge("start", "removed", null), edge("removed", "end", null))), "x", "X", 1)).diagnostic().code());
        }
    }

    @Test void bothConditionPortsCanChooseTheSameNextStep() {
        var doc = document(List.of(node("start", "START"), decision(), constant("shared"), end("shared")),
                List.of(edge("start", "decision", null), edge("decision", "shared", "TRUE"), edge("decision", "shared", "FALSE"), edge("shared", "end", null)));
        for (String value : List.of("yes", "no")) assertEquals(Map.of("name", "shared"), execute(compiler.compile(doc, "x", "X", 1), Map.of("name", value)).output());
    }

    @Test void compilesAndRunsOrderedDecisionTableBranchesAndDefaultOutput() {
        var inputSchema = Map.of("type", "object", "properties", Map.of("age", Map.of("type", "integer")), "required", List.of("age"));
        var outputSchema = Map.of("type", "object", "properties", Map.of("eligible", Map.of("type", "boolean")), "required", List.of("eligible"));
        var first = new LinkedHashMap<String, Object>(node("rule_1", "IF"));
        first.put("condition", inputCondition("GE", 18));
        var second = new LinkedHashMap<String, Object>(node("rule_2", "IF"));
        second.put("condition", inputCondition("GE", 0));
        var nodes = List.of(node("start", "START"), first, halt("result_1", true), second,
                halt("result_2", false), halt("no_match", false), node("end", "END"));
        var edges = List.of(edge("start", "rule_1", null), edge("rule_1", "result_1", "TRUE"),
                edge("rule_1", "rule_2", "FALSE"), edge("rule_2", "result_2", "TRUE"),
                edge("rule_2", "no_match", "FALSE"));
        var doc = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", inputSchema,
                "outputSchema", outputSchema, "nodes", nodes, "edges", edges), FlowDocument.class);
        var compilation = compiler.compileComponent(doc, "decision-table", "Decision table", 1);

        for (var result : List.of(
                Map.entry(25, Map.of("eligible", true)),
                Map.entry(12, Map.of("eligible", false)),
                Map.entry(-1, Map.of("eligible", false)))) {
            var execution = execute(compilation, Map.of("age", result.getKey()));
            assertEquals(ExecutionStatus.HALTED, execution.status(), String.valueOf(execution.error()));
            assertEquals(result.getValue(), execution.output());
        }
    }

    private Map<String, Object> decision() {
        return Map.of("id", "decision", "kind", "IF", "condition", Map.of("logic", "RULE", "left", Map.of("kind", "INPUT", "path", List.of("name")),
                "operator", "EQ", "right", Map.of("kind", "CONSTANT", "value", "yes")));
    }

    @Test void rejectsUnfinishedGraphsCyclesAndWrongTypesBeforeExecution() {
        var unfinished = document(List.of(node("start", "START"), end("map")), List.of());
        assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(unfinished, "x", "X", 1));
        var nodes = List.of(node("start", "START"), constant("map"), end("map"));
        assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(document(nodes,
                List.of(edge("start", "map", null), edge("map", "map", null))), "x", "X", 1));
        var wrong = Map.<String, Object>of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "CONSTANT", "value", 7)));
        assertEquals("BINDING_TYPE", assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(document(List.of(node("start", "START"), wrong),
                List.of(edge("start", "end", null))), "x", "X", 1)).diagnostic().code());
    }

    @Test void requiresSensitiveFlagsAcrossRenamesCleaningAndSensitiveAncestors() {
        var input = Map.<String, Object>of("type", "object", "x-sensitive", true, "properties", Map.of("name", TEXT), "required", List.of("name"));
        var nodes = List.of(node("start", "START"), Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "INPUT", "path", List.of("name"), "steps", List.of(Map.of("function", "TRIM", "version", 1))))));
        var original = document(nodes, List.of(edge("start", "end", null)));
        var unsafe = new FlowDocument("2.0", input, SCHEMA, original.nodes(), original.edges(), null);
        assertEquals("SENSITIVE_BINDING", assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(unsafe, "x", "X", 1)).diagnostic().code());
        var output = new LinkedHashMap<String, Object>(SCHEMA); output.put("x-sensitive", true);
        var safe = new FlowDocument("2.0", input, output, original.nodes(), original.edges(), null);
        var result = execute(compiler.compile(safe, "x", "X", 1), Map.of("name", " Private "));
        assertEquals(Map.of("name", "Private"), result.output());
        assertEquals("******", new com.yicore.runtime.contract.FieldSchema(output).redact(result.output()));
    }

    private ExecutionResult execute(FlowDocumentCompiler.Compilation compilation, Map<String, Object> input) {
        return new TreeChainRuntime(runtimeCompiler, registry).execute(runtimeCompiler.compile(compilation.ir()), input, ExecutionOptions.defaults());
    }
    private FlowDocument document(List<? extends Map<String, ?>> nodes, List<Map<String, Object>> edges) {
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", SCHEMA, "outputSchema", SCHEMA, "nodes", nodes, "edges", edges), FlowDocument.class);
    }
    private static Map<String, Object> node(String id, String kind) { return Map.of("id", id, "name", id, "kind", kind, "x", 0, "y", 0); }
    private static Map<String, Object> constant(String id) {
        return Map.of("id", id, "kind", "MAP", "outputSchema", SCHEMA, "inputs", Map.of("name", Map.of("kind", "CONSTANT", "value", id)));
    }
    private static Map<String, Object> end(String source) {
        return Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", source, "path", List.of("name"))));
    }
    private static Map<String, Object> inputCondition(String operator, Object value) {
        return Map.of("logic", "RULE", "left", Map.of("kind", "INPUT", "path", List.of("age")),
                "operator", operator, "right", Map.of("kind", "CONSTANT", "value", value));
    }
    private static Map<String, Object> halt(String id, boolean eligible) {
        return Map.of("id", id, "kind", "HALT", "haltStatus", "SUCCESS",
                "inputs", Map.of("eligible", Map.of("kind", "CONSTANT", "value", eligible)));
    }
    private static Map<String, Object> edge(String from, String to, String port) {
        var edge = new LinkedHashMap<String, Object>(); edge.put("id", from + "_" + to + "_" + port); edge.put("source", from); edge.put("target", to); edge.put("port", port); return edge;
    }
    private static MutableComponentRegistry registry() {
        var registry = new MutableComponentRegistry(); var bindings = new FieldBindingComponent();
        registry.register(bindings); registry.register(new FlowOutputComponent(bindings)); return registry;
    }
}
