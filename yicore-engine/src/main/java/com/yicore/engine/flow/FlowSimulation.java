/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yicore.common.exception.BizException;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.contract.FieldContractException;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.*;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.yicore.engine.flow.FlowModels.*;

/** Shared pure execution for previews and saved regression fixtures. */
@Service
public final class FlowSimulation {
    private final FlowDocumentCompiler compiler;
    private final ObjectMapper json;
    private final DefaultRuntimeCompiler previewCompiler;
    private final TreeChainRuntime runtime;
    public FlowSimulation(FlowDocumentCompiler compiler, ObjectMapper json) {
        this.compiler = compiler; this.json = json;
        var pure = new MutableComponentRegistry(); var fields = new FieldBindingComponent();
        pure.register(fields); pure.register(new FlowOutputComponent(fields)); pure.register(new CollectionProcessingComponent(json)); pure.register(new LoopResultComponent()); pure.register(new LoopGuardComponent()); pure.register(new DecisionTableRuntimeComponent());
        previewCompiler = new DefaultRuntimeCompiler(pure, (code, version) -> null);
        runtime = new TreeChainRuntime(previewCompiler, pure);
    }

    public PreviewResult run(FlowDocument document, String code, String name, PreviewRequest request, boolean redactOutput) {
        return run(document, code, name, request, redactOutput, Long.MAX_VALUE);
    }
    public PreviewResult run(FlowDocument document, String code, String name, PreviewRequest request, boolean redactOutput, long deadlineNanos) {
        return run(document, code, name, request, redactOutput, deadlineNanos, false);
    }
    public PreviewResult run(FlowDocument document, String code, String name, PreviewRequest request, boolean redactOutput, long deadlineNanos, boolean componentRules) {
        if (json.valueToTree(request).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1048576) throw new BizException(400, "试跑输入与模拟结果合计不能超过 1 MiB");
        String executionId = UUID.randomUUID().toString();
        FlowDocumentCompiler.Compilation compiled;
        try { compiled = componentRules ? compiler.compileComponent(document, code, name, 1) : compiler.compile(document, code, name, 1); }
        catch (FlowDocumentCompiler.InvalidDocument failure) { return failure(executionId, List.of(failure.diagnostic())); }
        Map<String, Object> input;
        try { input = object(new FieldSchema(document.inputSchema()).normalizeInput(request.input())); }
        catch (FieldContractException failure) { return failure(executionId, violations("INPUT", null, failure)); }
        var mocks = new LinkedHashMap<String, Map<String, Object>>();
        Set<String> decisionTableNodes = componentRules ? FlowProtocol.nodes(document).stream()
                .filter(node -> "ATOMIC".equals(node.kind()) && "decisionTable".equals(node.capability()))
                .map(FlowDocument.Node::id).collect(java.util.stream.Collectors.toSet()) : Set.of();
        for (var node : FlowProtocol.nodes(document)) if (Set.of("DATA", "COMPONENT", "ATOMIC", "SCRIPT").contains(node.kind())
                && !decisionTableNodes.contains(node.id())) {
            if (!request.mocks().containsKey(node.id())) return failure(executionId, List.of(new FlowDiagnostic("MOCK_REQUIRED", node.id(), null, "请填写该步骤的模拟输出")));
            try { mocks.put(node.id(), object(new FieldSchema(compiled.outputSchemas().get(node.id())).normalizeInput(request.mocks().get(node.id())))); }
            catch (FieldContractException failure) { return failure(executionId, violations("MOCK", node.id(), failure)); }
        }
        if (!java.util.stream.Stream.concat(mocks.keySet().stream(), decisionTableNodes.stream()).collect(java.util.stream.Collectors.toSet()).containsAll(request.mocks().keySet()))
            throw new BizException(400, "模拟配置包含未知步骤");
        ObjectNode tree = json.valueToTree(compiled.ir());
        replace((ObjectNode) tree.path("chain").path("root"), compiled, mocks);
        IrDocument mock = json.convertValue(tree, IrDocument.class);
        var limits = mock.limits();
        long remainingMs = deadlineNanos == Long.MAX_VALUE ? 10_000 : java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0) return failure(executionId, List.of(new FlowDiagnostic("REGRESSION_TIMEOUT", null, null, "整组回归超过 30 秒，请收紧样例规模")));
        mock = new IrDocument(mock.schemaVersion(), mock.chain(), new ExecutionLimits(Math.min(remainingMs, Math.min(10_000, limits.timeoutMs())), Math.min(1000, limits.maxIterations()),
                Math.min(16, limits.maxParallelism()), Math.min(32, limits.maxDepth()), Math.min(10_000, limits.maxNodeExecutions()), Math.min(4 * 1024 * 1024, limits.maxContextBytes())), mock.ui());
        var states = new java.util.concurrent.ConcurrentHashMap<String, String>();
        var options = ExecutionOptions.defaults();
        var result = runtime.execute(previewCompiler.compile(mock), input, new ExecutionOptions(executionId, event -> {
            String node = event.nodeId() == null ? null : compiled.nodeMap().get(event.nodeId());
            if (node == null) return;
            String state = switch (event.type()) { case NODE_SUCCEEDED -> "SUCCEEDED"; case NODE_FAILED -> "FAILED"; default -> null; };
            if (state != null) states.compute(node, (key, previous) -> "FAILED".equals(previous) ? previous : state);
        }, options.cancellationSource(), options.clock(), options.executor(), null));
        boolean success = result.status() == ExecutionStatus.SUCCEEDED;
        Object output = success ? redactOutput ? new FieldSchema(document.outputSchema()).redact(result.output()) : result.output() : Map.of();
        var diagnostics = success ? List.<FlowDiagnostic>of() : List.of(new FlowDiagnostic(result.error() == null ? "EXECUTION_FAILED" : result.error().code(),
                result.error() == null ? null : compiled.nodeMap().get(result.error().nodeId()), null, "试跑未完成，请检查此步骤的输入、处理配置和记录上限"));
        return new PreviewResult(executionId, success, result.durationMs(), output, diagnostics, Map.copyOf(states));
    }
    private void replace(ObjectNode node, FlowDocumentCompiler.Compilation compiled, Map<String, Map<String, Object>> mocks) {
        String kind = node.path("type").asText(), component = node.path("component").asText(), id = node.path("id").asText();
        String owner = compiled.nodeMap().get(id);
        if (mocks.containsKey(owner) && (id.endsWith("_atomic") || id.endsWith("_script"))) {
            node.removeAll(); node.put("id", id); node.put("type", "THEN"); return;
        }
        if (mocks.containsKey(owner) && id.endsWith("_project")) {
            var values = new LinkedHashMap<String, Object>();
            mocks.get(owner).forEach((key, value) -> { var binding = new LinkedHashMap<String, Object>(); binding.put("kind", "CONSTANT"); binding.put("value", value); values.put(key, binding); });
            ((ObjectNode) node.get("config")).set("bindings", json.valueToTree(values)); return;
        }
        if (kind.equals("COMPONENT_REF") || kind.equals("COMPONENT") && component.equals("dataOperation")) {
            String business = compiled.nodeMap().get(id);
            var bindings = new LinkedHashMap<String, Object>();
            mocks.get(business).forEach((key, value) -> { var binding = new LinkedHashMap<String, Object>(); binding.put("kind", "CONSTANT"); binding.put("value", value); bindings.put(key, binding); });
            String target = node.path("outputMap").path(kind.equals("COMPONENT_REF") ? "output" : "value").asText();
            var replacement = json.<ObjectNode>valueToTree(Map.of("id", id, "type", "COMPONENT", "component", "fieldMap", "config", Map.of("schema", compiled.outputSchemas().get(business), "bindings", bindings), "outputMap", Map.of("value", target)));
            node.removeAll(); node.setAll(replacement); return;
        }
        for (String child : List.of("body", "condition", "thenBranch", "elseBranch", "catchBody", "finallyBody", "defaultCase")) if (node.get(child) instanceof ObjectNode object) replace(object, compiled, mocks);
        if (node.path("children").isArray()) node.path("children").forEach(child -> replace((ObjectNode) child, compiled, mocks));
        if (node.path("cases").isObject()) node.path("cases").forEach(child -> replace((ObjectNode) child, compiled, mocks));
    }
    private static List<FlowDiagnostic> violations(String code, String node, FieldContractException failure) {
        return failure.violations().stream().map(v -> new FlowDiagnostic(code + "_" + v.code(), node, v.path(), "字段未通过契约校验，请检查必填项、类型与格式")).toList();
    }
    private static PreviewResult failure(String id, List<FlowDiagnostic> diagnostics) { return new PreviewResult(id, false, 0, Map.of(), diagnostics, Map.of()); }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) { return (Map<String, Object>) value; }
}
