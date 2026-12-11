/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.runtime.compile.*;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.ir.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static com.yicore.runtime.execute.InvocationTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class ComponentRefExecutionTest {
    private record ConnectionSnapshot(int revision) { }

    @Test
    void resourceSnapshotsAreSharedAcrossBranchesAndComponentsButRenewedForEachExecution() throws Exception {
        var current = new AtomicInteger(1);
        var loads = new AtomicInteger();
        var seen = new java.util.concurrent.ConcurrentLinkedQueue<Integer>();
        var components = registry(action("read", request -> {
            var snapshot = request.resources().snapshot(ConnectionSnapshot.class, "customer", () -> {
                loads.incrementAndGet(); return new ConnectionSnapshot(current.getAndIncrement());
            });
            seen.add(snapshot.revision()); return VoidResult.INSTANCE;
        }));
        var child = document("private", "1", componentNode("inside", "read"));
        var compiler = compiler(components, resolver(child, new FieldSchema(Map.of("type", "object"))));
        var doc = modern(thenNode("root", componentNode("first", "read"), reference("call", Map.of(), Map.of()),
                whenNode("parallel", componentNode("left", "read"), componentNode("right", "read"))));
        var chain = compiler.compile(doc); var runtime = runtime(compiler, components, null); var options = options();
        assertEquals(ExecutionStatus.SUCCEEDED, runtime.execute(chain, Map.of(), options).status());
        assertEquals(java.util.List.of(1, 1, 1, 1), java.util.List.copyOf(seen)); assertEquals(1, loads.get());
        seen.clear();
        assertEquals(ExecutionStatus.SUCCEEDED, runtime.execute(chain, Map.of(), options).status());
        assertEquals(java.util.List.of(2, 2, 2, 2), java.util.List.copyOf(seen)); assertEquals(2, loads.get());
    }

    private static final FieldSchema INPUT = new FieldSchema(Map.of("type", "object", "properties", Map.of(
            "name", Map.of("type", "string", "default", "访客"))));
    private static final FieldSchema OUTPUT = new FieldSchema(Map.of("type", "object", "properties", Map.of(
            "greeting", Map.of("type", "string")), "required", List.of("greeting")));

    @Test void tracesOnlyRedactedPublicValuesAndRecordsInvocationAncestry() throws Exception {
        var events = new java.util.concurrent.CopyOnWriteArrayList<com.yicore.runtime.trace.TraceEvent>();
        var components = registry(action("work", request -> { request.vars().set("output.greeting", "private value"); return VoidResult.INSTANCE; }));
        var output = new FieldSchema(Map.of("type", "object", "properties", Map.of("greeting", Map.of("type", "string", "x-sensitive", true))));
        var compiler = compiler(components, resolver(document("private", "1", componentNode("work", "work")), output));
        var defaults = ExecutionOptions.defaults();
        var options = new ExecutionOptions("trace-component", events::add, defaults.cancellationSource(), defaults.clock(), defaults.executor(), null);
        var result = runtime(compiler, components, null).execute(compiler.compile(modern(reference("call", Map.of(), Map.of("output", "output.result")))), Map.of(), options);
        assertEquals(Map.of("result", Map.of("greeting", "private value")), result.output());
        var complete = events.stream().filter(e -> "call".equals(e.nodeId()) && e.type() == com.yicore.runtime.trace.TraceEventType.NODE_SUCCEEDED).findFirst().orElseThrow();
        assertEquals(Map.of("greeting", "******"), complete.details().get("publicOutput"));
        var privateStep = events.stream().filter(e -> "work".equals(e.nodeId())).findFirst().orElseThrow();
        var path = (List<?>) privateStep.details().get("callPath");
        assertEquals("greeting", ((Map<?, ?>) path.getFirst()).get("componentCode"));
        assertEquals("call", ((Map<?, ?>) path.getFirst()).get("callNodeId"));
        assertFalse(new ObjectMapper().writeValueAsString(events.stream().map(com.yicore.runtime.trace.TraceEvent::details).toList()).contains("private value"));
    }

    @Test
    void componentLocalNodeBudgetIsEnforcedAndFailureKeepsThePublicNodeIdentity() throws Exception {
        var components = registry(action("work", request -> VoidResult.INSTANCE));
        var child = document("private", "1", thenNode("private-root", componentNode("a", "work"), componentNode("b", "work")));
        child = new IrDocument(child.schemaVersion(), child.chain(), new ExecutionLimits(500, 10, 1, 16, 2, 10000), child.ui());
        var compiler = compiler(components, resolver(child, new FieldSchema(Map.of("type", "object"))));
        var result = runtime(compiler, components, null).execute(compiler.compile(modern(reference("call", Map.of(), Map.of()))), Map.of(), options());
        assertEquals(com.yicore.runtime.error.ErrorCodes.RUNTIME_NODE_LIMIT, result.error().code());
        assertEquals("call", result.error().nodeId());
        assertEquals(Map.of(), result.error().details());
    }

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void nestedComponentParallelismSharesGlobalPermitsWithoutDeadlocking() throws Exception {
        var calls = new AtomicInteger();
        var components = registry(action("work", request -> { calls.incrementAndGet(); return VoidResult.INSTANCE; }));
        var child = document("private", "1", whenNode("inside", componentNode("a", "work"), componentNode("b", "work")));
        child = new IrDocument(child.schemaVersion(), child.chain(), new ExecutionLimits(1000, 100, 1, 32, 100, 10000), child.ui());
        var compiler = compiler(components, resolver(child, new FieldSchema(Map.of("type", "object"))));
        var doc = modern(whenNode("outside", reference("one", Map.of(), Map.of()), reference("two", Map.of(), Map.of())));
        doc = new IrDocument(doc.schemaVersion(), doc.chain(), new ExecutionLimits(2000, 100, 1, 32, 100, 10000), doc.ui());
        var result = runtime(compiler, components, null).execute(compiler.compile(doc), Map.of(), ExecutionOptions.defaults());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status()); assertEquals(4, calls.get());
    }

    @Test
    void localHaltProjectsPublicFieldsAndContinuesParentWithIsolatedRepeatedCalls() throws Exception {
        var calls = new AtomicInteger();
        var components = registry(action("child", request -> {
            assertFalse(request.input().contains("vars.secret"));
            assertFalse(request.input().contains("vars.childLocal"));
            request.vars().set("vars.childLocal", true);
            request.vars().set("output.greeting", "你好 " + request.input().get("input.name"));
            request.vars().set("output.private", "hidden");
            calls.incrementAndGet(); return VoidResult.INSTANCE;
        }), action("parent", request -> { request.vars().set("output.continued", true); return VoidResult.INSTANCE; }));
        var child = document("private-implementation", "3", thenNode("child-root", componentNode("work", "child"), haltNode("end", "SUCCESS")));
        var compiler = compiler(components, resolver(child, OUTPUT));
        var root = thenNode("root", reference("one", Map.of("name", "input.missing"), Map.of("output", "output.first")),
                reference("two", Map.of("name", "input.name"), Map.of("greeting", "output.second")), componentNode("after", "parent"));
        var result = runtime(compiler, components, null).execute(compiler.compile(modern(root)), Map.of("name", "客户"), options());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("first", Map.of("greeting", "你好 访客"), "second", "你好 客户", "continued", true), result.output());
        assertEquals(2, calls.get());
    }

    @Test
    void rejectsInputsBeforeExecutingAndRejectsOutputsBeforeMutatingParent() throws Exception {
        var calls = new AtomicInteger();
        var components = registry(action("bad", request -> {
            calls.incrementAndGet(); request.vars().set("output.greeting", 12); return VoidResult.INSTANCE;
        }));
        var compiler = compiler(components, resolver(document("private", "1", componentNode("work", "bad")), OUTPUT));
        var compiled = compiler.compile(modern(reference("call", Map.of("name", "input.name"), Map.of("greeting", "output.result"))));
        var runtime = runtime(compiler, components, null);
        var inputError = runtime.execute(compiled, Map.of("name", 12), options());
        assertEquals("YC-COMPONENT-INPUT", inputError.error().code()); assertEquals(0, calls.get());
        var outputError = runtime.execute(compiled, Map.of("name", "a"), options());
        assertEquals("YC-COMPONENT-OUTPUT", outputError.error().code());
        assertEquals(Map.of(), outputError.output()); assertEquals(1, calls.get());
    }

    @Test
    void enforcesSchemaPublicFieldsAndContractHash() throws Exception {
        var components = registry(action("work", request -> VoidResult.INSTANCE));
        var child = document("private", "1", componentNode("work", "work"));
        var compiler = compiler(components, resolver(child, OUTPUT));
        var node = reference("call", Map.of(), Map.of());
        assertThrows(CompileException.class, () -> compiler.compile(new IrDocument("1.0", modern(node).chain(), ExecutionLimits.defaults(), UiMetadata.empty())));
        String first = compiler.compile(modern(node)).semanticHash();
        var changed = new FieldSchema(Map.of("type", "object", "properties", Map.of("greeting", Map.of("type", "string", "default", "new"))));
        assertNotEquals(first, compiler(components, resolver(child, changed)).compile(modern(node)).semanticHash());
        assertThrows(CompileException.class, () -> compiler.compile(modern(reference("call", Map.of(), Map.of("private", "output.stolen")))));
        assertThrows(CompileException.class, () -> compiler.compile(modern(reference("call", Map.of("input.name", "input.name"), Map.of()))));
        assertThrows(CompileException.class, () -> compiler.compile(modern(reference("call", Map.of(), Map.of("output.greeting", "output.greeting")))));
    }

    @Test
    void componentFailureIsPublicAndDoesNotPropagateChildHaltOrPrivateDetails() throws Exception {
        var components = registry();
        var compiler = compiler(components, resolver(document("private", "1", haltNode("private-node", "FAILURE")), OUTPUT));
        var result = runtime(compiler, components, null).execute(compiler.compile(modern(reference("call", Map.of(), Map.of()))), Map.of(), options());
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("YC-COMPONENT-FAILED", result.error().code());
        assertEquals("call", result.error().nodeId());
        assertEquals(Map.of(), result.error().details());
    }

    @Test
    void codecPreservesVersionedPublicReference() {
        var node = reference("call", Map.of(), Map.of());
        var document = modern(node);
        var ui = new UiMetadata(Map.of("call", new UiPosition(10, 20)), Map.of(), List.of(), null, List.of());
        var valid = new IrDocument("1.1", document.chain(), document.limits(), ui);
        assertEquals(valid, IrCodec.shared().decode(IrCodec.shared().encode(valid)));
    }

    @Test
    void recursiveComponentVersionsAreRejected() throws Exception {
        var reference = reference("recurse", Map.of(), Map.of());
        var compiler = compiler(registry(), resolver(modern(reference), OUTPUT));
        assertThrows(CompileException.class, () -> compiler.compile(modern(reference)));
    }

    @Test
    void publicFieldsNamedValueAndResultAreMappedAsFieldsAndChildTimeoutIsTighter() throws Exception {
        var components = registry(action("work", request -> {
            assertTrue(request.deadline().remaining().toMillis() <= 100);
            request.vars().set("output.value", "field"); request.vars().set("output.result", true);
            return VoidResult.INSTANCE;
        }));
        var child = document("private", "1", componentNode("inside", "work"));
        child = new IrDocument(child.schemaVersion(), child.chain(), new ExecutionLimits(100, 100, 1, 16, 100, 10000), child.ui());
        var output = new FieldSchema(Map.of("type", "object", "properties", Map.of("value", Map.of("type", "string"), "result", Map.of("type", "boolean"))));
        var compiler = compiler(components, resolver(child, output));
        var node = reference("call", Map.of(), Map.of("value", "output.text", "result", "output.success"));
        var result = runtime(compiler, components, null).execute(compiler.compile(modern(node)), Map.of(), options());
        assertEquals(Map.of("text", "field", "success", true), result.output());
    }

    private static ChainDefinitionResolver resolver(IrDocument child, FieldSchema output) {
        return new ChainDefinitionResolver() {
            @Override public ComponentDefinition resolveComponent(String code, String version) {
                return "greeting".equals(code) && "1".equals(version)
                        ? new ComponentDefinition(new ComponentInvocation(code, version, INPUT, output), child) : null;
            }
        };
    }
    private static IrDocument modern(NodeDefinition node) {
        return new IrDocument("1.1", new ChainDefinition("parent", "Parent", "1", node, List.of()), ExecutionLimits.defaults(), UiMetadata.empty());
    }
    private static NodeDefinition reference(String id, Map<String, String> input, Map<String, String> output) {
        return new ObjectMapper().convertValue(Map.of("id", id, "type", "COMPONENT_REF", "componentRef",
                Map.of("code", "greeting", "version", "1"), "inputMap", input, "outputMap", output), NodeDefinition.class);
    }
}
