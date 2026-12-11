/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.ScriptReference;
import com.yicore.runtime.ir.UiMetadata;
import com.yicore.runtime.ir.UiPosition;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static com.yicore.runtime.compile.CompilerFixture.componentRef;
import static com.yicore.runtime.compile.CompilerFixture.component;
import static com.yicore.runtime.compile.CompilerFixture.componentNode;
import static com.yicore.runtime.compile.CompilerFixture.document;
import static com.yicore.runtime.compile.CompilerFixture.forNode;
import static com.yicore.runtime.compile.CompilerFixture.ifNode;
import static com.yicore.runtime.compile.CompilerFixture.node;
import static com.yicore.runtime.compile.CompilerFixture.registry;
import static com.yicore.runtime.compile.CompilerFixture.scriptNodeWithLibrary;
import static com.yicore.runtime.compile.CompilerFixture.switchNode;
import static com.yicore.runtime.compile.CompilerFixture.thenNode;
import static com.yicore.runtime.compile.CompilerFixture.tryNode;
import static com.yicore.runtime.compile.CompilerFixture.variable;
import static com.yicore.runtime.compile.CompilerFixture.whenNode;
import static com.yicore.runtime.compile.CompilerFixture.whileNode;
import static com.yicore.runtime.compile.CompilerFixture.withHandlers;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultRuntimeCompilerTest {
    private static final String SCHEMA = ErrorCodes.COMPILE_SCHEMA;
    private static final String REFERENCE = ErrorCodes.COMPILE_REFERENCE;
    private static final String CYCLE = ErrorCodes.COMPILE_CYCLE;

    @Test
    void compilesTerminalFieldsAndCanonicalHash() {
        NodeDefinition halt = CompilerFixture.node(
                "halt", NodeType.HALT, List.of(), null, null, null, null, Map.of(), null,
                null, null, List.of(), null, null, Map.of(), null, null, null, null,
                null, null, null, Map.of(), Map.of(),
                " failure ", " private\nmessage\u0000 ", null, null, Map.of());
        CompiledChain compiled = compiler(registry()).compile(document("matrix", "1", thenNode(
                "root", forNode("loop", 1, node("break", NodeType.BREAK)),
                CompilerFixture.script("script", "price-script", "2"), halt)));

        assertEquals("loop", compiled.root().children().get(0).body().breakTargetId());
        assertEquals("groovy", compiled.root().children().get(1).language());
        assertEquals(new ScriptReference("price-script", "2", "none"),
                compiled.root().children().get(1).scriptRef());
        assertEquals("FAILURE", compiled.root().children().get(2).haltStatus());
        assertEquals("private message", compiled.root().children().get(2).haltMessage());
        assertEquals("5a50524914f26241b4f2be4ffb390c7be008038cf1de49a7e5936a3882ad76c9",
                compiled.semanticHash());
    }

    @Test
    void compilesImmutableTreeWithResolvedComponentsAndExecutionFields() {
        var action = component("writeOrder", ComponentKind.ACTION,
                Set.of("input.orderId"), Set.of("vars.order", "output.status"));
        var condition = component("hasOrder", ComponentKind.CONDITION,
                Set.of("vars.order"), Set.of());
        MutableComponentRegistry components = registry(action, condition);
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("headers", new ArrayList<>(List.of("original")));
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("request", nested);
        NodeDefinition write = CompilerFixture.node(
                "write", NodeType.COMPONENT, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, "writeOrder", config, new ResiliencePolicy(500, 2, 25), null, null, null,
                null, null, null, Map.of("id", "input.orderId"),
                Map.of("value", "output.status"), null, null, null, null, Map.of()
        );
        NodeDefinition root = thenNode("root", write, ifNode("choice",
                componentNode("condition", "hasOrder", Map.of()), node("selected", NodeType.HALT)));
        IrDocument document = CompilerFixture.document(
                "orders", "Orders", "7", root,
                List.of(variable("vars.order", MergePolicy.LAST)), ExecutionLimits.defaults(),
                new UiMetadata(Map.of("root", new UiPosition(10, 0)), Map.of(), List.of(), null, List.of())
        );

        CompiledChain compiled = compiler(components).compile(document);
        ((List<Object>) nested.get("headers")).set(0, "changed");
        config.put("late", true);

        assertEquals("orders", compiled.code());
        assertEquals("Orders", compiled.name());
        assertEquals("7", compiled.version());
        assertEquals(ExecutionLimits.defaults(), compiled.limits());
        assertEquals(List.of(variable("vars.order", MergePolicy.LAST)), compiled.variables());
        assertEquals(NodeType.THEN, compiled.root().type());
        CompiledNode compiledWrite = compiled.root().children().getFirst();
        assertSame(action, compiledWrite.component());
        assertEquals(Map.of("request", Map.of("headers", List.of("original"))), compiledWrite.config());
        assertEquals(Set.of("input.orderId"), compiledWrite.readPaths());
        assertEquals(Set.of("output.status", "vars.order"), compiledWrite.writePaths());
        assertEquals(new ResiliencePolicy(500, 2, 25), compiledWrite.resilience());
        assertEquals(Map.of("id", "input.orderId"), compiledWrite.inputMap());
        assertEquals(Map.of("value", "output.status"), compiledWrite.outputMap());
        assertEquals("write", compiledWrite.sourceNodeId());
        assertEquals(64, compiled.semanticHash().length());
        assertThrows(UnsupportedOperationException.class, () -> compiled.root().children().clear());
        assertThrows(UnsupportedOperationException.class, () -> compiledWrite.config().put("x", true));
        assertThrows(UnsupportedOperationException.class, () -> compiled.variables().clear());
    }

    @Test
    void invocationInputMapUsesContextPathsWithoutJsonPathPrefixAndKeepsArrayIndexes() {
        NodeDefinition root = CompilerFixture.node(
                "script", NodeType.SCRIPT, List.of(), null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, Map.of("input.itemId", "vars.items.0.id"), Map.of(), null, null,
                "groovy", new ScriptReference("risk", "1", "none"), Map.of()
        );

        CompiledNode compiled = compiler(registry()).compile(document("mapping", "1", root)).root();

        assertEquals(Map.of("input.itemId", "vars.items.0.id"), compiled.inputMap());
        assertEquals(Set.of("vars.items.0.id"), compiled.readPaths());
    }

    @Test
    void normalizesNodeHandlersToTryAndStripsHandlersFromBody() {
        var action = component("call", ComponentKind.ACTION, Set.of(), Set.of("vars.value"));
        NodeDefinition original = componentNode("call-node", "call", Map.of("value", 1));
        NodeDefinition protectedNode = withHandlers(
                original,
                node("recover", NodeType.HALT),
                List.of("YC-COMPONENT-*"),
                "failure",
                node("cleanup", NodeType.HALT)
        );

        CompiledNode normalized = compiler(registry(action)).compile(document("normalize", "1", protectedNode)).root();

        assertEquals(NodeType.TRY, normalized.type());
        assertEquals("call-node", normalized.sourceNodeId());
        assertEquals(List.of("YC-COMPONENT-*"), normalized.catchMatch());
        assertEquals("failure", normalized.catchAs());
        assertEquals(NodeType.COMPONENT, normalized.body().type());
        assertEquals("call-node", normalized.body().sourceNodeId());
        assertNull(normalized.body().catchBody());
        assertNull(normalized.body().finallyBody());
        assertEquals("recover", normalized.catchBody().sourceNodeId());
        assertEquals("cleanup", normalized.finallyBody().sourceNodeId());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFailures")
    void rejectsMalformedDocumentsAndNodeStructuresWithStableSchemaCode(String name, IrDocument document) {
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document));
    }

    @Test
    void acceptsOnlyNoneFunctionLibraryVersionForScripts() {
        DefaultRuntimeCompiler compiler = compiler(registry());

        assertDoesNotThrow(() -> compiler.compile(document("script-none", "1",
                scriptNodeWithLibrary("script", "price-script", "2.0", "none"))));
        assertCompileCode(SCHEMA, () -> compiler.compile(document("script-library", "1",
                scriptNodeWithLibrary("script", "price-script", "2.0", "functions-1"))));
    }

    private static Stream<Arguments> schemaFailures() {
        return Stream.of(
                Arguments.of("null document", null),
                Arguments.of("unsupported schema", new IrDocument("2.0",
                        new ChainDefinition("chain", "Chain", "1", node("root", NodeType.HALT), List.of()),
                        ExecutionLimits.defaults(), UiMetadata.empty())),
                Arguments.of("missing chain", new IrDocument(
                        "1.1", null, ExecutionLimits.defaults(), UiMetadata.empty())),
                Arguments.of("blank chain code", new IrDocument("1.1",
                        new ChainDefinition(" ", "Chain", "1", node("root", NodeType.HALT), List.of()),
                        ExecutionLimits.defaults(), UiMetadata.empty())),
                Arguments.of("blank chain version", new IrDocument("1.1",
                        new ChainDefinition("chain", "Chain", " ", node("root", NodeType.HALT), List.of()),
                        ExecutionLimits.defaults(), UiMetadata.empty())),
                Arguments.of("missing root", new IrDocument("1.1",
                        new ChainDefinition("chain", "Chain", "1", null, List.of()),
                        ExecutionLimits.defaults(), UiMetadata.empty())),
                Arguments.of("blank node id", document("chain", "1", node(" ", NodeType.HALT))),
                Arguments.of("duplicate node id", document("chain", "1", thenNode("root",
                        node("same", NodeType.HALT), node("same", NodeType.HALT)))),
                Arguments.of("missing node type", document("chain", "1", node("root", null))),
                Arguments.of("component missing code", document("chain", "1", componentNode("root", " ", Map.of()))),
                Arguments.of("then with body", document("chain", "1", CompilerFixture.node(
                        "root", NodeType.THEN, List.of(), node("body", NodeType.HALT), null, null, null, Map.of(),
                        null, null, null, List.of(), null, null, Map.of(), null, null, null, null, null, null,
                        null, Map.of(), Map.of(), null, null, null, null, Map.of()))),
                Arguments.of("if missing condition", document("chain", "1", ifNode(
                        "root", null, node("then", NodeType.HALT)))),
                Arguments.of("if missing then", document("chain", "1", ifNode(
                        "root", componentNode("condition", "condition", Map.of()), null))),
                Arguments.of("for missing times", document("chain", "1", forNode(
                        "root", null, node("body", NodeType.HALT)))),
                Arguments.of("for missing body", document("chain", "1", forNode("root", 1, null))),
                Arguments.of("iterator missing path", document("chain", "1", CompilerFixture.node(
                        "root", NodeType.ITERATOR, List.of(), node("body", NodeType.HALT), null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        " ", null, null, Map.of(), Map.of(), null, null, null, null, Map.of()))),
                Arguments.of("pre missing children", document("chain", "1", node("root", NodeType.PRE))),
                Arguments.of("script missing fixed ref", document("chain", "1", node("root", NodeType.SCRIPT))),
                Arguments.of("halt invalid status", document("chain", "1", CompilerFixture.node(
                        "root", NodeType.HALT, List.of(), null, null, null, null, Map.of(), null, null, null,
                        List.of(), null, null, Map.of(), null, null, null, null, null, null, null,
                        Map.of(), Map.of(), "UNKNOWN", null, null, null, Map.of())))
        );
    }

    @Test
    void rejectsMissingAndDuplicateComponentReferencesWithStableCodes() {
        MutableComponentRegistry duplicateRegistry = registry(component(
                "registered", ComponentKind.ACTION, Set.of(), Set.of()));
        var duplicateDescriptors = new com.yicore.runtime.component.ComponentRegistry() {
            @Override
            public com.yicore.runtime.component.RuntimeComponent require(String code) {
                return duplicateRegistry.require(code);
            }

            @Override
            public java.util.Optional<com.yicore.runtime.component.RuntimeComponent> find(String code) {
                return duplicateRegistry.find(code);
            }

            @Override
            public java.util.Collection<com.yicore.runtime.component.ComponentDescriptor> descriptors() {
                var descriptor = duplicateRegistry.descriptors().iterator().next();
                return List.of(descriptor, descriptor);
            }

            @Override
            public java.util.Collection<EntrySnapshot> entriesSnapshot() {
                var entry = duplicateRegistry.entriesSnapshot().iterator().next();
                return List.of(entry, entry);
            }
        };

        assertCompileCode(REFERENCE, "root", () -> compiler(registry()).compile(
                document("missing", "1", componentNode("root", "absent", Map.of()))));
        assertCompileCode(ErrorCodes.COMPILE_COMPONENT_DUPLICATE, () -> compiler(duplicateDescriptors).compile(
                document("duplicate", "1", componentNode("root", "registered", Map.of()))));
    }

    @Test
    void seesComponentsRegisteredBeforeEachCompileCall() {
        MutableComponentRegistry components = registry(
                component("early", ComponentKind.ACTION, Set.of(), Set.of()));
        DefaultRuntimeCompiler compiler = compiler(components);
        compiler.compile(document("early-chain", "1", componentNode("early-node", "early", Map.of())));
        var late = component("late", ComponentKind.ACTION, Set.of(), Set.of("vars.late"));
        components.register(late);

        CompiledChain compiled = compiler.compile(
                document("late-chain", "1", componentNode("late-node", "late", Map.of())));

        assertSame(late, compiled.root().component());
        assertEquals(Set.of("vars.late"), compiled.root().writePaths());
    }

    @Test
    void keepsOneComponentSnapshotAcrossDefinitionChildCompilation() {
        var early = component("early", ComponentKind.ACTION, Set.of(), Set.of("vars.early"));
        var late = component("late", ComponentKind.SWITCH, Set.of(), Set.of("vars.late"));
        MutableComponentRegistry components = registry(early);
        IrDocument child = document("child", "1", componentNode("child-node", "late", Map.of()));
        AtomicBoolean registered = new AtomicBoolean();
        ChainDefinitionResolver resolver = (code, version) -> {
            if (registered.compareAndSet(false, true)) {
                components.register(late);
            }
            return new ComponentDefinition(new ComponentInvocation(code, version, new com.yicore.runtime.contract.FieldSchema(Map.of("type", "object")), new com.yicore.runtime.contract.FieldSchema(Map.of("type", "object"))), child);
        };
        DefaultRuntimeCompiler compiler = compiler(components, resolver);
        IrDocument parent = document("parent", "1", thenNode("root",
                componentNode("early-node", "early", Map.of()),
                componentRef("child-ref", "child", "1")));

        assertCompileCode(REFERENCE, () -> compiler.compile(parent));

        CompiledChain nextCompile = compiler.compile(document(
                "late-chain", "1", componentNode("late-node", "late", Map.of())));
        assertSame(late, nextCompile.root().component());
        assertEquals(ComponentKind.SWITCH, nextCompile.root().componentKind());
    }

    @Test
    void resolvesComponentAndDescriptorFromOneCompileSnapshot() {
        var captured = component("stable", ComponentKind.ACTION,
                Set.of("input.captured"), Set.of("vars.captured"));
        var mismatched = component("stable", ComponentKind.SWITCH,
                Set.of("input.mismatched"), Set.of("vars.mismatched"));
        com.yicore.runtime.component.ComponentDescriptor descriptor =
                new com.yicore.runtime.component.ComponentDescriptor(
                        captured.code(), captured.kind(), captured.contract());
        com.yicore.runtime.component.ComponentRegistry components = new com.yicore.runtime.component.ComponentRegistry() {
            @Override
            public com.yicore.runtime.component.RuntimeComponent require(String code) {
                return mismatched;
            }

            @Override
            public java.util.Optional<com.yicore.runtime.component.RuntimeComponent> find(String code) {
                return java.util.Optional.of(mismatched);
            }

            @Override
            public java.util.Collection<com.yicore.runtime.component.ComponentDescriptor> descriptors() {
                return List.of(descriptor);
            }

            @Override
            public java.util.Collection<EntrySnapshot> entriesSnapshot() {
                return List.of(new EntrySnapshot(captured, descriptor));
            }
        };

        CompiledNode compiled = compiler(components).compile(
                document("snapshot", "1", componentNode("node", "stable", Map.of()))).root();

        assertSame(captured, compiled.component());
        assertEquals(ComponentKind.ACTION, compiled.componentKind());
        assertEquals(Set.of("input.captured"), compiled.readPaths());
        assertEquals(Set.of("vars.captured"), compiled.writePaths());
    }

    @Test
    void compilesNearestLoopTargetAndValidatesSafeLoopFields() {
        CompiledChain nested = compiler(registry()).compile(document("loops", "1",
                forNode("outer", 2, forNode("inner", 1, node("break", NodeType.BREAK)))));

        assertEquals("inner", nested.root().body().body().breakTargetId());
        assertEquals(Set.of("$.input.count"), compiler(registry()).compile(document("path", "1",
                forNode("loop", "$.input.count", node("break", NodeType.BREAK)))).root().readPaths());

        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document("unsafe-for", "1",
                forNode("loop", "$.input..count", node("break", NodeType.BREAK)))));
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document("overflow-for", "1",
                forNode("loop", new java.math.BigInteger("2147483648"), node("break", NodeType.BREAK)))));
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document("unsafe-iterator", "1",
                CompilerFixture.node(
                        "loop", NodeType.ITERATOR, List.of(), node("body", NodeType.BREAK), null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        "$.input..items", null, null, Map.of(), Map.of(), null, null,
                        null, null, Map.of()))));
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document("alias", "1",
                CompilerFixture.node(
                        "loop", NodeType.ITERATOR, List.of(), node("body", NodeType.BREAK), null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        "$.input.items", "input.item", null, Map.of(), Map.of(), null, null,
                        null, null, Map.of()))));
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document("duplicate-alias", "1",
                CompilerFixture.node(
                        "loop", NodeType.ITERATOR, List.of(), node("body", NodeType.BREAK), null, null, null,
                        Map.of(), null, null, null, List.of(), null, null, Map.of(), null, null, null, null,
                        "$.input.items", "entry", "entry", Map.of(), Map.of(), null, null,
                        null, null, Map.of()))));
    }

    @Test
    void rejectsBreakOutsideLoopButAllowsNestedLoopBreak() {
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(
                document("break", "1", node("break", NodeType.BREAK))));

        CompiledChain compiled = compiler(registry()).compile(document("loop", "1",
                forNode("loop", 3, thenNode("body", node("break", NodeType.BREAK)))));

        assertEquals(NodeType.BREAK, compiled.root().body().children().getFirst().type());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedTryNodes")
    void rejectsMalformedTryCatchFinallyWithStableSchemaCode(String name, NodeDefinition root) {
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(document("try", "1", root)));
    }

    private static Stream<Arguments> malformedTryNodes() {
        return Stream.of(
                Arguments.of("missing body", tryNode("root", null, null, List.of(), null,
                        node("finally", NodeType.HALT))),
                Arguments.of("no catch or finally", tryNode("root", node("body", NodeType.HALT), null,
                        List.of(), null, null)),
                Arguments.of("catch match without body", tryNode("root", node("body", NodeType.HALT), null,
                        List.of("YC-*"), "error", null)),
                Arguments.of("catch body without match", tryNode("root", node("body", NodeType.HALT),
                        node("catch", NodeType.HALT), List.of(), "error", null)),
                Arguments.of("catch body without alias", tryNode("root", node("body", NodeType.HALT),
                        node("catch", NodeType.HALT), List.of("YC-*"), " ", null)),
                Arguments.of("finally handlers itself", tryNode("root", node("body", NodeType.HALT), null,
                        List.of(), null, withHandlers(node("finally", NodeType.HALT),
                                node("nested-catch", NodeType.HALT), List.of("YC-*"), "error", null)))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidLimits")
    void rejectsInvalidAndAboveHardMaximumLimits(String name, ExecutionLimits limits) {
        assertCompileCode(SCHEMA, () -> compiler(registry()).compile(
                CompilerFixture.document("limits", "Limits", "1", node("root", NodeType.HALT),
                        List.of(), limits, UiMetadata.empty())));
    }

    private static Stream<Arguments> invalidLimits() {
        ExecutionLimits max = ExecutionLimits.hardMax();
        return Stream.of(
                Arguments.of("timeout non-positive", new ExecutionLimits(0, 1, 1, 1, 1, 1)),
                Arguments.of("iterations non-positive", new ExecutionLimits(1, 0, 1, 1, 1, 1)),
                Arguments.of("parallelism non-positive", new ExecutionLimits(1, 1, 0, 1, 1, 1)),
                Arguments.of("depth non-positive", new ExecutionLimits(1, 1, 1, 0, 1, 1)),
                Arguments.of("nodes non-positive", new ExecutionLimits(1, 1, 1, 1, 0, 1)),
                Arguments.of("context non-positive", new ExecutionLimits(1, 1, 1, 1, 1, 0)),
                Arguments.of("timeout above hard max", new ExecutionLimits(max.timeoutMs() + 1,
                        1, 1, 1, 1, 1)),
                Arguments.of("iterations above hard max", new ExecutionLimits(1,
                        max.maxIterations() + 1, 1, 1, 1, 1)),
                Arguments.of("parallelism above hard max", new ExecutionLimits(1,
                        1, max.maxParallelism() + 1, 1, 1, 1)),
                Arguments.of("depth above hard max", new ExecutionLimits(1,
                        1, 1, max.maxDepth() + 1, 1, 1)),
                Arguments.of("nodes above hard max", new ExecutionLimits(1,
                        1, 1, 1, max.maxNodeExecutions() + 1, 1)),
                Arguments.of("context above hard max", new ExecutionLimits(1,
                        1, 1, 1, 1, max.maxContextBytes() + 1))
        );
    }

    @Test
    void detectsParallelWriteConflictsUsingComponentContractsAndMergePolicies() {
        var left = component("left", ComponentKind.ACTION, Set.of("input.left"), Set.of("vars.total"));
        var right = component("right", ComponentKind.ACTION, Set.of("input.right"), Set.of("vars.total"));
        MutableComponentRegistry components = registry(left, right);
        NodeDefinition root = whenNode("parallel",
                componentNode("left-node", "left", Map.of()), componentNode("right-node", "right", Map.of()));

        assertCompileCode(ErrorCodes.COMPILE_WRITE_CONFLICT,
                () -> compiler(components).compile(document("reject", "1", root)));

        IrDocument mergeable = CompilerFixture.document("merge", "Merge", "1", root,
                List.of(variable("vars.total", MergePolicy.SUM)), ExecutionLimits.defaults(), UiMetadata.empty());
        CompiledChain compiled = compiler(components).compile(mergeable);

        assertEquals(Set.of("vars.total"), compiled.root().writePaths());
        assertEquals(Set.of("input.left", "input.right"), compiled.root().readPaths());
    }

    @ParameterizedTest
    @MethodSource("overlappingParallelWritePaths")
    void rejectsAncestorDescendantParallelWritesInEitherBranchOrder(String firstPath, String secondPath) {
        var first = component("first", ComponentKind.ACTION, Set.of(), Set.of(firstPath));
        var second = component("second", ComponentKind.ACTION, Set.of(), Set.of(secondPath));
        NodeDefinition root = whenNode("parallel",
                componentNode("first-node", "first", Map.of()),
                componentNode("second-node", "second", Map.of()));

        assertCompileCode(ErrorCodes.COMPILE_WRITE_CONFLICT,
                () -> compiler(registry(first, second)).compile(document("overlap", "1", root)));
    }

    private static Stream<Arguments> overlappingParallelWritePaths() {
        return Stream.of(
                Arguments.of("vars.parent", "vars.parent.child"),
                Arguments.of("vars.parent.child", "vars.parent"),
                Arguments.of("vars.items.0", "vars.items.0.name"),
                Arguments.of("vars.items.0.name", "vars.items.0")
        );
    }

    @Test
    void mergePolicyOnlyExemptsExactSameDeclaredPath() {
        var parent = component("parent", ComponentKind.ACTION, Set.of(), Set.of("vars.parent"));
        var child = component("child", ComponentKind.ACTION, Set.of(), Set.of("vars.parent.child"));
        NodeDefinition root = whenNode("parallel",
                componentNode("parent-node", "parent", Map.of()),
                componentNode("child-node", "child", Map.of()));
        IrDocument document = CompilerFixture.document("overlap", "Overlap", "1", root,
                List.of(variable("vars.parent", MergePolicy.LAST)), ExecutionLimits.defaults(), UiMetadata.empty());

        assertCompileCode(ErrorCodes.COMPILE_WRITE_CONFLICT,
                () -> compiler(registry(parent, child)).compile(document));
    }

    @ParameterizedTest
    @MethodSource("nonConditionNodes")
    void rejectsIfAndWhileConditionsThatAreNotConditionKind(NodeDefinition root) {
        MutableComponentRegistry components = registry(
                component("action", ComponentKind.ACTION, Set.of(), Set.of()),
                component("condition", ComponentKind.CONDITION, Set.of(), Set.of())
        );

        assertCompileCode(SCHEMA, () -> compiler(components).compile(document("condition", "1", root)));
    }

    private static Stream<NodeDefinition> nonConditionNodes() {
        return Stream.of(
                ifNode("if", componentNode("bad-condition", "action", Map.of()), node("then", NodeType.HALT)),
                whileNode("while", componentNode("bad-condition", "action", Map.of()), node("body", NodeType.HALT))
        );
    }

    @Test
    void acceptsConditionComponentForIfAndWhile() {
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, Set.of("vars.ready"), Set.of()));
        CompiledChain compiled = compiler(components).compile(document("condition", "1", thenNode("root",
                ifNode("if", componentNode("if-condition", "condition", Map.of()), node("then", NodeType.HALT)),
                whileNode("while", componentNode("while-condition", "condition", Map.of()),
                        node("body", NodeType.BREAK)))));

        assertEquals(ComponentKind.CONDITION,
                compiled.root().children().getFirst().condition().component().kind());
    }

    @Test
    void validatesSwitchSelectorCasesAndDefault() {
        var switchComponent = component("route", ComponentKind.SWITCH, Set.of("vars.tier"), Set.of());
        var action = component("action", ComponentKind.ACTION, Set.of(), Set.of());
        MutableComponentRegistry components = registry(switchComponent, action);

        assertCompileCode(SCHEMA, () -> compiler(components).compile(document("switch", "1",
                switchNode("switch", null, Map.of("A", node("a", NodeType.HALT)), null))));
        assertCompileCode(SCHEMA, () -> compiler(components).compile(document("switch", "1",
                switchNode("switch", componentNode("selector", "action", Map.of()),
                        Map.of("A", node("a", NodeType.HALT)), null))));

        Map<String, NodeDefinition> blankCase = new LinkedHashMap<>();
        blankCase.put(" ", node("a", NodeType.HALT));
        assertCompileCode(SCHEMA, () -> compiler(components).compile(document("switch", "1",
                switchNode("switch", componentNode("selector", "route", Map.of()), blankCase, null))));

        Map<String, NodeDefinition> whitespaceDistinctCases = new LinkedHashMap<>();
        whitespaceDistinctCases.put("A", node("a", NodeType.HALT));
        whitespaceDistinctCases.put(" A ", node("b", NodeType.HALT));
        CompiledChain whitespaceDistinct = compiler(components).compile(document("switch-exact", "1",
                switchNode("switch", componentNode("selector", "route", Map.of()),
                        whitespaceDistinctCases, null)));
        assertEquals(List.of("A", " A "), List.copyOf(whitespaceDistinct.root().cases().keySet()));

        assertCompileCode(SCHEMA, () -> compiler(components).compile(document("switch", "1",
                switchNode("switch", componentNode("selector", "route", Map.of()),
                        Map.of("A", node("a", NodeType.HALT)), node(" ", NodeType.HALT)))));
        assertCompileCode(SCHEMA, () -> compiler(components).compile(document("switch", "1",
                switchNode("switch", componentNode("selector", "route", Map.of()), Map.of(), null))));

        CompiledChain compiled = compiler(components).compile(document("switch", "1",
                switchNode("switch", componentNode("selector", "route", Map.of()),
                        Map.of("A", node("a", NodeType.HALT)), node("default", NodeType.HALT))));
        assertEquals(List.of("A"), List.copyOf(compiled.root().cases().keySet()));
        assertEquals("default", compiled.root().defaultCase().sourceNodeId());
    }

    @Test
    void preservesSwitchCaseInsertionOrderThroughDefinitionAndCompilation() {
        var route = component("route", ComponentKind.SWITCH, Set.of(), Set.of());
        LinkedHashMap<String, NodeDefinition> cases = new LinkedHashMap<>();
        cases.put("B", node("b", NodeType.HALT));
        cases.put("A", node("a", NodeType.HALT));
        NodeDefinition definition = switchNode(
                "switch", componentNode("selector", "route", Map.of()), cases, null);

        CompiledChain compiled = compiler(registry(route)).compile(document("switch", "1", definition));

        assertEquals(List.of("B", "A"), List.copyOf(definition.cases().keySet()));
        assertEquals(List.of("B", "A"), List.copyOf(compiled.root().cases().keySet()));
    }

    @Test
    void compileReportPreservesImmutableDiagnosticsAndExceptionCause() {
        List<CompileReport.Diagnostic> warnings = new ArrayList<>();
        warnings.add(new CompileReport.Diagnostic("YC-COMPILE-WARNING", "warning", "node"));
        CompileReport report = new CompileReport(List.of(), warnings);
        warnings.clear();

        assertFalse(report.hasErrors());
        assertTrue(report.hasWarnings());
        assertEquals(1, report.warnings().size());
        assertThrows(UnsupportedOperationException.class, () -> report.warnings().clear());

        IllegalArgumentException cause = new IllegalArgumentException("raw detail");
        CompileException exception = new CompileException(SCHEMA, "stable", cause);
        assertEquals(SCHEMA, exception.code());
        assertSame(cause, exception.getCause());
        assertEquals(List.of(new CompileReport.Diagnostic(SCHEMA, "stable", null)), exception.report().errors());
        assertFalse(exception.getMessage().contains("IllegalArgumentException"));
    }

    @Test
    void compiledCollectionsDoNotAliasRawMutableIrCollections() {
        var action = component("action", ComponentKind.ACTION, Set.of(), Set.of());
        List<NodeDefinition> children = new ArrayList<>();
        children.add(componentNode("action-node", "action", Map.of()));
        Map<String, String> inputMap = new LinkedHashMap<>(Map.of("x", "vars.x"));
        NodeDefinition root = CompilerFixture.node(
                "root", NodeType.THEN, children, null, null, null, null, Map.of(), null, null, null,
                List.of(), null, null, Map.of(), null, null, null, null, null, null, null, inputMap, Map.of(), null, null, null, null, Map.of()
        );

        CompiledChain compiled = compiler(registry(action)).compile(document("immutable", "1", root));
        children.clear();
        inputMap.clear();

        assertEquals(1, compiled.root().children().size());
        assertEquals(Map.of("x", "vars.x"), compiled.root().inputMap());
        assertEquals(Map.of(), compiled.root().extensions());
        assertThrows(UnsupportedOperationException.class, () -> compiled.root().inputMap().put("x", "y"));
        assertThrows(UnsupportedOperationException.class, () -> compiled.root().extensions().put("x", true));
    }

    @Test
    void compiledChainCanonicalConstructorDeepCopiesVariableDefaults() {
        List<Object> nested = new ArrayList<>(List.of("original"));
        Map<String, Object> defaultValue = new LinkedHashMap<>();
        defaultValue.put("nested", nested);
        VariableDefinition variable = new VariableDefinition(
                "vars.value", "json", com.yicore.runtime.ir.VariableDirection.LOCAL, false, defaultValue, MergePolicy.REJECT, null, null);

        CompiledChain chain = new CompiledChain(
                "immutable", "Immutable", "1", null, List.of(variable), ExecutionLimits.defaults(), "hash");
        nested.set(0, "changed");
        defaultValue.put("late", true);

        assertEquals(Map.of("nested", List.of("original")), chain.variables().getFirst().defaultValue());
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) chain.variables().getFirst().defaultValue()).put("x", true));
    }

    @Test
    void compilerRequiresRegisteredCustomStrategyAndPreservesTheFullVariableContract() {
        VariableDefinition variable = new VariableDefinition(
                "vars.value",
                "json",
                VariableDirection.LOCAL,
                false,
                Map.of("nested", List.of("value")),
                MergePolicy.CUSTOM,
                "merge",
                "description"
        );
        IrDocument document = CompilerFixture.document(
                "variables", "Variables", "1", node("halt", NodeType.HALT),
                List.of(variable), ExecutionLimits.defaults(), UiMetadata.empty());
        ContextMergeStrategyRegistry strategies = ContextMergeStrategyRegistry.of(Map.of(
                "merge", (path, values) -> values.getLast().value()
        ));

        CompileException missing = assertThrows(
                CompileException.class,
                () -> compiler(registry()).compile(document)
        );
        CompiledChain compiled = new DefaultRuntimeCompiler(
                registry(),
                (code, version) -> null,
                new SemanticHasher(),
                strategies
        ).compile(document);

        assertEquals(SCHEMA, missing.code());
        assertEquals(variable, compiled.variables().getFirst());
        assertFalse(compiled.variables().getFirst().defaultValue() == variable.defaultValue());
    }

    @Test
    void compiledChainCanonicalConstructorRejectsNullUnsafeAndCyclicVariableDefaults() {
        List<Object> cyclic = new ArrayList<>();
        cyclic.add(cyclic);

        assertThrows(NullPointerException.class, () -> new CompiledChain(
                "invalid", null, "1", null, java.util.Arrays.asList((VariableDefinition) null),
                ExecutionLimits.defaults(), ""));
        assertThrows(IllegalArgumentException.class, () -> new CompiledChain(
                "invalid", null, "1", null,
                List.of(new VariableDefinition("vars.value", "json", com.yicore.runtime.ir.VariableDirection.LOCAL, false, new Object(), MergePolicy.REJECT, null, null)),
                ExecutionLimits.defaults(), ""));
        assertThrows(IllegalArgumentException.class, () -> new CompiledChain(
                "invalid", null, "1", null,
                List.of(new VariableDefinition("vars.value", "json", com.yicore.runtime.ir.VariableDirection.LOCAL, false, cyclic, MergePolicy.REJECT, null, null)),
                ExecutionLimits.defaults(), ""));
    }

    private static final class ResolverFailure extends RuntimeException {
        private ResolverFailure(String message) {
            super(message);
        }
    }

    private static DefaultRuntimeCompiler compiler(com.yicore.runtime.component.ComponentRegistry components) {
        return compiler(components, (code, version) -> null);
    }

    private static CompiledChain compiledChain(String code, String version) {
        return new CompiledChain(code, code, version, null, List.of(),
                ExecutionLimits.defaults(), "");
    }

    private static DefaultRuntimeCompiler compiler(
            com.yicore.runtime.component.ComponentRegistry components,
            ChainDefinitionResolver resolver
    ) {
        return new DefaultRuntimeCompiler(components, resolver);
    }

    private static void assertCompileCode(String code, String nodeId, Runnable compilation) {
        CompileException exception = assertThrows(CompileException.class, compilation::run);
        assertEquals(code, exception.code(), exception.getMessage());
        assertTrue(exception.report().hasErrors());
        assertEquals(nodeId, exception.report().errors().getFirst().nodeId());
    }

    private static void assertCompileCode(String code, Runnable compilation) {
        CompileException exception = assertThrows(CompileException.class, compilation::run);
        assertEquals(code, exception.code(), exception.getMessage());
        assertTrue(exception.report().hasErrors());
    }
}
