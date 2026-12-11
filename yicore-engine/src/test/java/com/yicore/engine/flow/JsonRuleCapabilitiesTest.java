/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.DataOperationRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.runtime.component.*;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.execute.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class JsonRuleCapabilitiesTest {
    final ObjectMapper json = new ObjectMapper();
    final MutableComponentRegistry registry = new MutableComponentRegistry();
    final DefaultRuntimeCompiler runtime = new DefaultRuntimeCompiler(registry, (code, version) -> null);
    final FlowDocumentCompiler compiler = new FlowDocumentCompiler(json, mock(ComponentArtifactRepository.class), mock(ResourceAccessService.class), runtime, mock(DataOperationRepository.class));
    final Map<String,Object> text = Map.of("type", "string"), number = Map.of("type", "integer");
    JsonRuleCapabilitiesTest() {
        var fields = new FieldBindingComponent(); registry.register(fields); registry.register(new FlowOutputComponent(fields)); registry.register(new LoopGuardComponent()); registry.register(new LoopResultComponent());
        compiler.setAtomicRegistry(registry);
    }
    @Test void registeredCapabilityAppearsAndReceivesBoundConfigWithTypedResult() {
        var calls = new AtomicInteger(); registerEcho(calls);
        var catalog = new com.yicore.engine.service.impl.YcComponentQueryServiceImpl(registry).list();
        assertTrue(catalog.stream().anyMatch(c -> c.getNodeId().equals("customEcho") && c.isAuthoring() && c.getConfigSchema().containsKey("required")));
        assertTrue(catalog.stream().filter(c -> c.getNodeId().equals("fieldMap")).noneMatch(c -> c.isAuthoring()));
        var doc = atomDocument("customEcho", object(Map.of("text", text)), Map.of("text", ref("INPUT", null, "name")), object(Map.of("result", text)), Map.of());
        var result = execute(doc, Map.of("name", "${input.secret}"));
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
        assertEquals(Map.of("result", "${input.secret}"), result.output()); assertEquals(1, calls.get());
        assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compile(doc, "public", "Public", 1));
    }
    @Test void httpAtomicCapabilityCannotBeCompiled() {
        var args = object(Map.of("url", text, "body", text, "headers", object(Map.of("X-Test", text))));
        var values = Map.of("url", constant("https://example.test/data"), "body", ref("INPUT", null, "name"), "headers", constant(Map.of("X-Test", "yes")));
        var doc = atomDocument("httpRequest", args, values, object(Map.of("result", object(Map.of("status", text)))), Map.of("method", "POST"));
        var failure = assertThrows(FlowDocumentCompiler.InvalidDocument.class,
                () -> compiler.compileComponent(doc, "http", "HTTP", 1));
        assertEquals("CAPABILITY_MISSING", failure.diagnostic().code());
        assertEquals("atom", failure.diagnostic().nodeId());
    }
    @Test void previewMocksExternalCapabilitiesAndNeverInvokesThem() {
        var calls = new AtomicInteger(); registerEcho(calls);
        var doc = atomDocument("customEcho", object(Map.of("text", text)), Map.of("text", ref("INPUT", null, "name")), object(Map.of("result", text)), Map.of());
        var simulation = new FlowSimulation(compiler, json);
        var preview = simulation.run(doc, "preview", "Preview", new FlowModels.PreviewRequest(1, "hash", Map.of("name", "actual"), Map.of("atom", Map.of("result", "mock"))), false, Long.MAX_VALUE, true);
        assertTrue(preview.success(), preview.diagnostics().toString()); assertEquals(Map.of("result", "mock"), preview.output()); assertEquals(0, calls.get());
    }
    @Test void forExecutesBodyExactlyAndCollectsIndexIncludingZeroIterations() {
        for (int count : List.of(0, 3)) {
            var body = document("body", object(Map.of()), object(Map.of("index", number)), List.of(), Map.of("index", ref("INDEX", null)), List.of());
            var node = map("id", "repeat", "kind", "FOR", "loop", Map.of("times", constant(count), "maxIterations", 5, "body", body), "inputs", Map.of());
            var doc = loopDocument(node, object(Map.of()), object(Map.of("index", number)));
            var result = execute(doc, Map.of()); assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
            assertEquals(count, ((List<?>)result.output().get("items")).size());
            if (count > 0) assertEquals(Map.of("index", 2), ((List<?>)result.output().get("items")).get(2));
        }
    }
    @Test void iteratorBindsCurrentRecordAndEnforcesLimitWithoutTruncation() {
        var body = document("body", object(Map.of()), object(Map.of("name", text)), List.of(), Map.of("name", ref("ITEM", null, "name")), List.of());
        var row = object(Map.of("name", text));
        var node = map("id", "repeat", "kind", "ITERATOR", "loop", Map.of("source", ref("INPUT", null, "rows"), "maxIterations", 2, "body", body), "inputs", Map.of());
        var doc = loopDocument(node, object(Map.of("rows", Map.of("type", "array", "items", row))), row);
        assertEquals(Map.of("items", List.of(Map.of("name", "Ada"))), execute(doc, Map.of("rows", List.of(Map.of("name", "Ada")))).output());
        assertEquals(ExecutionStatus.FAILED, execute(doc, Map.of("rows", List.of(Map.of("name", "a"), Map.of("name", "b"), Map.of("name", "c")))).status());
    }
    @Test void whileUpdatesExplicitStateAndStopsWhenConditionChanges() {
        var bool = Map.<String,Object>of("type", "boolean"); var state = object(Map.of("running", bool));
        var body = document("body", state, state, List.of(), Map.of("running", constant(false)), List.of());
        var node = map("id", "repeat", "kind", "WHILE", "loop", Map.of("maxIterations", 3, "body", body), "inputs", Map.of("running", constant(true)), "condition", Map.of("logic", "RULE", "left", ref("INPUT", null, "running"), "operator", "EQ", "right", constant(true)));
        var result = execute(loopDocument(node, object(Map.of()), state), Map.of());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error())); assertEquals(List.of(Map.of("running", false)), result.output().get("items"));
        var endless = document("body", state, state, List.of(), Map.of("running", constant(true)), List.of());
        node.put("loop", Map.of("maxIterations", 2, "body", endless));
        assertEquals(ExecutionStatus.FAILED, execute(loopDocument(node, object(Map.of()), state), Map.of()).status());
    }
    @Test void rejectsOldProtocolDuplicateScopeIdsAndBreakOutsideLoop() {
        var valid = document("root", object(Map.of()), object(Map.of()), List.of(), Map.of(), List.of());
        var old = json.valueToTree(valid); ((com.fasterxml.jackson.databind.node.ObjectNode)old).put("documentVersion", "1.0");
        assertThrows(IllegalArgumentException.class, () -> FlowProtocol.require(json.convertValue(old, FlowDocument.class)));
        var outside = document("root", object(Map.of()), object(Map.of()), List.of(map("id", "stop", "kind", "BREAK")), Map.of(), List.of());
        assertThrows(FlowDocumentCompiler.InvalidDocument.class, () -> compiler.compileComponent(outside, "break", "Break", 1));
    }
    @Test void registeredGatewayActionsBindJsonParameters() {
        var actions = mock(com.yicore.engine.action.ActionRegistry.class);
        var method = new com.yicore.engine.action.ActionMethodMeta(); method.setCode("echo"); method.setParams(List.of());
        org.mockito.Mockito.when(actions.getAction("registered", "echo")).thenReturn(method); compiler.setActions(actions);
        var processor = mock(com.yicore.engine.runtime.action.ActionTriggerProcessor.class);
        org.mockito.Mockito.when(processor.execute(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            var config = (com.yicore.engine.runtime.normalize.ActionTriggerConfig) invocation.getArgument(0);
            assertEquals(com.yicore.engine.gateway.GatewayService.RouteStrategy.ROUND_ROBIN, config.routeStrategy());
            return "action:" + config.params().get("text");
        });
        registry.register(new com.yicore.engine.runtime.action.ActionTriggerRuntimeComponent(processor, new NormalizedComponentConfigCodec(), new RuntimeComponentFailureMapper()));
        var doc = atomDocument("actionTrigger", object(Map.of("text", text)), Map.of("text", ref("INPUT", null, "name")), object(Map.of("result", text)), Map.of("subjectCode", "registered", "actionCode", "echo"));
        assertEquals(Map.of("result", "action:hello"), execute(doc, Map.of("name", "hello")).output());
    }
    @Test void scriptBindsInputsAndMapsItsEntireJsonResult() {
        var output = object(Map.of("result", text));
        var script = map("id", "script", "kind", "SCRIPT", "script", Map.of("code", "echo", "version", "1", "language", "groovy"), "inputSchema", object(Map.of("name", text)), "inputs", Map.of("name", ref("INPUT", null, "name")), "outputSchema", output);
        var doc = document("root", object(Map.of("name", text)), output, List.of(script), Map.of("result", ref("NODE", "script", "result")), List.of());
        var ir = compiler.compileComponent(doc, "script", "Script", 1).ir();
        var runner = new TreeChainRuntime(runtime, registry, request -> new com.yicore.runtime.script.ScriptExecutionResult(true, request.input().get("name"), null), () -> "script-test");
        var result = runner.execute(runtime.compile(ir), Map.of("name", "Ada"), ExecutionOptions.defaults());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error())); assertEquals(Map.of("result", "Ada"), result.output());
    }
    @Test void breakStopsLoopBeforeCollectingAnIncompleteIteration() {
        var body = document("body", object(Map.of()), object(Map.of()), List.of(map("id", "stop", "kind", "BREAK")), Map.of(), List.of());
        var node = map("id", "repeat", "kind", "FOR", "loop", Map.of("times", constant(5), "maxIterations", 5, "body", body), "inputs", Map.of());
        var result = execute(loopDocument(node, object(Map.of()), object(Map.of())), Map.of());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error())); assertEquals(List.of(), result.output().get("items"));
    }
    @Test void switchChoosesOneTerminalBranchAndHaltReturnsItsOutput() {
        var output = object(Map.of("result", text));
        var nodes = List.of(map("id", "start", "kind", "START"),
                map("id", "choose", "kind", "SWITCH", "selector", ref("INPUT", null, "mode"), "cases", List.of("ok")),
                map("id", "success", "kind", "HALT", "haltStatus", "SUCCESS", "inputs", Map.of("result", constant("done"))),
                map("id", "failure", "kind", "HALT", "haltStatus", "FAILED"), map("id", "end", "kind", "END"));
        var edges = List.of(map("id", "a", "source", "start", "target", "choose", "port", "NEXT"),
                map("id", "b", "source", "choose", "target", "success", "port", "ok"),
                map("id", "c", "source", "choose", "target", "failure", "port", "DEFAULT"));
        var document = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", object(Map.of("mode", text)),
                "outputSchema", output, "nodes", nodes, "edges", edges), FlowDocument.class);
        var success = execute(document, Map.of("mode", "ok"));
        assertEquals(ExecutionStatus.HALTED, success.status()); assertEquals(Map.of("result", "done"), success.output());
        assertEquals(ExecutionStatus.FAILED, execute(document, Map.of("mode", "other")).status());
    }
    @Test void protocolRejectsUnknownFieldsAndNestedDuplicateNodeIds() {
        var valid = document("root", object(Map.of()), object(Map.of()), List.of(), Map.of(), List.of());
        var unknown = json.valueToTree(valid); ((com.fasterxml.jackson.databind.node.ObjectNode) unknown).put("el", "THEN(a,b)");
        assertThrows(IllegalArgumentException.class, () -> json.convertValue(unknown, FlowDocument.class));
        var duplicate = map("id", "repeat", "kind", "FOR", "loop", Map.of("times", constant(1), "maxIterations", 1, "body", valid));
        assertThrows(IllegalArgumentException.class, () -> FlowProtocol.require(loopDocument(duplicate, object(Map.of()), object(Map.of()))));
    }
    private void registerEcho(AtomicInteger calls) { registry.register(new RuntimeComponent() {
        public String code() { return "customEcho"; } public ComponentKind kind() { return ComponentKind.ACTION; }
        public ComponentContract contract() { return new ComponentContract(Set.of(), Set.of(), Map.of("required", List.of("text"), "properties", Map.of("text", "string"))); }
        public ComponentResult execute(ComponentRequest request) { calls.incrementAndGet(); return new ValueResult(request.config().get("text")); }
    }); }
    private FlowDocument atomDocument(String capability, Map<String,Object> input, Map<String,?> values, Map<String,Object> output, Map<String,Object> config) {
        return document("root", object(Map.of("name", text)), output, List.of(map("id", "atom", "kind", "ATOMIC", "capability", capability, "config", config, "inputSchema", input, "inputs", values, "outputSchema", output)), Map.of("result", ref("NODE", "atom", "result")), List.of());
    }
    private FlowDocument loopDocument(Map<String,Object> node, Map<String,Object> input, Map<String,Object> item) {
        return document("root", input, object(Map.of("items", Map.of("type", "array", "items", item))), List.of(node), Map.of("items", ref("NODE", "repeat", "items")), List.of());
    }
    private FlowDocument document(String prefix, Map<String,Object> input, Map<String,Object> output, List<Map<String,Object>> middle, Map<String,?> bindings, List<Map<String,Object>> ignored) {
        var nodes = new ArrayList<Map<String,Object>>(); nodes.add(map("id", prefix+"Start", "kind", "START")); nodes.addAll(middle); nodes.add(map("id", prefix+"End", "kind", "END", "inputs", bindings));
        var edges = new ArrayList<Map<String,Object>>(); for (int i=1;i<nodes.size();i++) if (!Set.of("BREAK", "HALT").contains(nodes.get(i-1).get("kind"))) edges.add(Map.of("id", prefix+i, "source", nodes.get(i-1).get("id"), "target", nodes.get(i).get("id"), "port", "NEXT"));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", input, "outputSchema", output, "nodes", nodes, "edges", edges), FlowDocument.class);
    }
    private ExecutionResult execute(FlowDocument document, Map<String,Object> input) { var ir = compiler.compileComponent(document, "test", "Test", 1).ir(); com.yicore.runtime.ir.IrCodec.shared().encode(ir); return new TreeChainRuntime(runtime, registry).execute(runtime.compile(ir), input, ExecutionOptions.defaults()); }
    private static Map<String,Object> object(Map<String,Object> properties) { return Map.of("type", "object", "properties", properties, "required", new ArrayList<>(properties.keySet())); }
    private static Map<String,Object> constant(Object value) { return Map.of("kind", "CONSTANT", "value", value); }
    private static Map<String,Object> ref(String kind, String node, String... path) { var value = map("kind", kind, "path", List.of(path)); if (node != null) value.put("nodeId", node); return value; }
    private static Map<String,Object> map(Object... pairs) { var value = new LinkedHashMap<String,Object>(); for (int i=0;i<pairs.length;i+=2) value.put((String)pairs[i], pairs[i+1]); return value; }
}
