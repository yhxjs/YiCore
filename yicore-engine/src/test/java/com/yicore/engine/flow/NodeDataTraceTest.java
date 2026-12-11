/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.*;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NodeDataTraceTest {
    @Test void typedFieldExecutionEmitsRedactedInputAndCommittedOutputForPublishedRuntimeNodes() throws Exception {
        var result = run(Map.of("name", "Ada", "privateField", "secret"));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        var data = result.trace().stream().filter(e -> e.type() == TraceEventType.NODE_INPUT || e.type() == TraceEventType.NODE_OUTPUT).toList();
        assertEquals(2, data.size());
        assertEquals(List.of(TraceEventType.NODE_INPUT, TraceEventType.NODE_OUTPUT), data.stream().map(e -> e.type()).toList());
        assertTrue(data.stream().allMatch(e -> e.details().get("value").equals(Map.of("name", "Ada", "privateField", "******"))));
        assertTrue(data.stream().allMatch(e -> e.nodeId().equals("typed") && e.attempt() == 1));
        assertTrue(result.trace().stream().filter(e -> e.type() == TraceEventType.NODE_SUCCEEDED).allMatch(e -> e.sequence() > data.getLast().sequence()));
    }

    @Test void fieldValidationFailureKeepsItsInputAndDoesNotRecordAnOutput() throws Exception {
        var result = run(Map.of("name", 42, "privateField", "secret"));
        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(1, result.trace().stream().filter(e -> e.type() == TraceEventType.NODE_INPUT).count());
        assertFalse(result.trace().stream().anyMatch(e -> e.type() == TraceEventType.NODE_OUTPUT));
        assertFalse(result.trace().toString().contains("secret"));
    }

    @Test void recordsResolvedBindingsAsTheTypedNodesInput() throws Exception {
        var result = run(Map.of("name", "  Ada  ", "privateField", "secret"), true);
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        var input = result.trace().stream().filter(e -> e.type() == TraceEventType.NODE_INPUT).findFirst().orElseThrow();
        var output = result.trace().stream().filter(e -> e.type() == TraceEventType.NODE_OUTPUT).findFirst().orElseThrow();
        assertEquals("Ada", ((Map<?, ?>) input.details().get("value")).get("name"));
        assertEquals("Ada", ((Map<?, ?>) output.details().get("value")).get("name"));
        assertFalse(result.trace().toString().contains("secret"));
    }

    private ExecutionResult run(Map<String, Object> input) throws Exception {
        return run(input, false);
    }
    private ExecutionResult run(Map<String, Object> input, boolean clean) throws Exception {
        var json = new ObjectMapper();
        var tree = json.readTree("""
                {"schemaVersion":"1.1","chain":{"code":"trace-data","version":"1","root":{
                 "id":"typed","type":"COMPONENT","component":"fieldMap","config":{
                   "source":"input","direction":"INPUT","schema":{"type":"object","properties":{
                     "name":{"type":"string"},"privateField":{"type":"string","x-sensitive":true}},"required":["name"]}}}}}
                """);
        if (clean) {
            var config = (com.fasterxml.jackson.databind.node.ObjectNode) tree.at("/chain/root/config"); config.remove("source");
            config.set("bindings", json.valueToTree(Map.of("name", Map.of("kind", "REFERENCE", "path", "input.name", "steps", List.of(Map.of("function", "TRIM", "version", 1))),
                    "privateField", Map.of("kind", "REFERENCE", "path", "input.privateField"))));
        }
        var document = json.convertValue(tree, IrDocument.class);
        var registry = new MutableComponentRegistry(); registry.register(new FieldBindingComponent());
        var compiler = new DefaultRuntimeCompiler(registry, (code, version) -> null);
        return new TreeChainRuntime(compiler, registry).execute(compiler.compile(document), input, ExecutionOptions.defaults());
    }
}
