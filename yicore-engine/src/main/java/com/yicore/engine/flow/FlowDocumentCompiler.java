/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.ir.*;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.yicore.engine.flow.FlowDocument.*;

/** Compiles acyclic single-step routing to immutable runtime IR; each chosen step runs once. */
@Service
public final class FlowDocumentCompiler {
    public static final String VERSION = "json-2.0";
    private com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    @org.springframework.beans.factory.annotation.Autowired
    public void setReleases(com.yicore.engine.runtime.registry.ReleaseDependencies releases) { this.releases = releases; }
    private com.yicore.runtime.component.MutableComponentRegistry atomicRegistry;
    private com.yicore.engine.action.ActionRegistry actions;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAtomicRegistry(com.yicore.runtime.component.MutableComponentRegistry registry) { this.atomicRegistry = registry; }
    @org.springframework.beans.factory.annotation.Autowired
    public void setActions(com.yicore.engine.action.ActionRegistry actions) { this.actions = actions; }
    private final ObjectMapper json;
    private final ComponentArtifactRepository components;
    private final ResourceAccessService access;
    private final RuntimeCompiler runtime;
    private final com.yicore.engine.dataaccess.DataOperationRepository operations;
    public FlowDocumentCompiler(ObjectMapper json, ComponentArtifactRepository components, ResourceAccessService access, RuntimeCompiler runtime,
            com.yicore.engine.dataaccess.DataOperationRepository operations) {
        this.json = json; this.components = components; this.access = access; this.runtime = runtime; this.operations = operations;
    }
    public record Compilation(IrDocument ir, String compiledHash, Map<String, String> nodeMap, List<Map<String, String>> dependencies,
            Map<String, Map<String, Object>> outputSchemas) { }
    public static final class InvalidDocument extends RuntimeException {
        private final FlowDiagnostic diagnostic;
        InvalidDocument(String code, String node, String field, String message) { super(message); diagnostic = new FlowDiagnostic(code, node, field, message); }
        public FlowDiagnostic diagnostic() { return diagnostic; }
    }
    public Compilation compile(FlowDocument document, String code, String name, int version) {
        return new Reduction(document, false).compile(code, name, version, code);
    }
    public Compilation compileComponent(FlowDocument document, String code, String name, int version) {
        return new Reduction(document, true).compile(code, name, version, code);
    }
    /** A fragment is checked in its source flow's tenant before its own draft exists. */
    public Compilation compileFragment(FlowDocument document, String sourceCode, String code, String name) {
        return new Reduction(document, false).compile(code, name, 1, sourceCode);
    }

    private final class Reduction {
        private final FlowDocument document;
        private final Map<String, Node> nodes = new LinkedHashMap<>();
        private final Map<String, List<Edge>> outgoing = new HashMap<>(), incoming = new HashMap<>();
        private final Map<String, Map<String, Object>> schemas = new HashMap<>();
        private final Map<String, String> nodeMap = new LinkedHashMap<>();
        private final Map<String, UiPosition> positions = new LinkedHashMap<>();
        private final List<VariableDefinition> variables = new ArrayList<>();
        private final List<Map<String, String>> dependencies = new ArrayList<>();
        private String endId;

        private final boolean componentRules;
        private Map<String, Object> itemSchema;
        private String itemPath;
        private Map<String, Object> conditionInputSchema;
        private String conditionInputPath;
        private String scope = "root", inputSource = "input", resultPath;
        private boolean inLoop;
        private String flowInput() { return "vars.input_" + scope; }
        private String cursor() { return "vars.cursor_" + scope; }
        Reduction(FlowDocument document, boolean componentRules) { this.document = document; this.componentRules = componentRules; }
        Compilation compile(String code, String name, int version, String tenantSourceCode) {
            try { FlowProtocol.require(document); } catch (IllegalArgumentException invalid) { fail("PROTOCOL", null, null, invalid.getMessage()); }
            var root = build(code, name, version);
            properties(document.outputSchema()).keySet().forEach(field -> variables.add(new VariableDefinition(
                    "output." + field, "json", VariableDirection.OUTPUT, false, null, MergePolicy.REJECT, null, null)));
            var definition = new IrDocument("1.1", new ChainDefinition(code, name, Integer.toString(version), root, variables),
                    document.limits() == null ? ExecutionLimits.defaults() : document.limits(), new UiMetadata(positions, Map.of(), List.of(), null, List.of()));
            try {
                var compiled = runtime.compile(definition);
                if (releases != null) { releases.requireDraftDependencies(compiled, access.tenantByCode(ResourceAccessService.Type.FLOW, tenantSourceCode)); dependencies.clear(); dependencies.addAll(releases.describe(compiled)); }
                return new Compilation(definition, compiled.semanticHash(), Map.copyOf(nodeMap), List.copyOf(dependencies), Map.copyOf(schemas));
            } catch (CompileException failure) {
                String runtimeId = failure.report().errors().getFirst().nodeId();
                var invalid = new InvalidDocument("RUNTIME_VALIDATION", runtimeId == null ? null : nodeMap.get(runtimeId), null, "运行结构、执行预算或固定依赖未通过校验");
                invalid.initCause(failure); throw invalid;
            }
        }
        private NodeDefinition build(String code, String name, int version) {
            ownerCode = code;
            if (document == null || !"2.0".equals(document.documentVersion())) fail("DOCUMENT_VERSION", null, null, "不支持的业务文档版本");
            objectSchema(document.inputSchema(), null); objectSchema(document.outputSchema(), null);
            if (document.nodes() == null || document.nodes().size() > 200 || document.edges() == null || document.edges().size() > 600) fail("DOCUMENT_SIZE", null, null, "最多 200 个节点、600 条连线");
            for (Node node : document.nodes()) {
                if (node == null || node.id() == null || !node.id().matches("[A-Za-z][A-Za-z0-9_]{0,63}") || nodes.putIfAbsent(node.id(), node) != null) fail("NODE_ID", null, null, "节点标识无效或重复");
                if (!Double.isFinite(node.x()) || !Double.isFinite(node.y())) fail("POSITION", node.id(), null, "节点位置无效");
            }
            var edgeIds = new HashSet<String>();
            for (Edge edge : document.edges()) {
                if (edge == null || edge.id() == null || !edgeIds.add(edge.id()) || !nodes.containsKey(edge.source()) || !nodes.containsKey(edge.target())) fail("EDGE", null, null, "连线标识重复或端点不存在");
                outgoing.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(edge);
                incoming.computeIfAbsent(edge.target(), ignored -> new ArrayList<>()).add(edge);
            }
            var starts = nodes.values().stream().filter(n -> "START".equals(n.kind())).toList();
            var ends = nodes.values().stream().filter(n -> "END".equals(n.kind())).toList();
            if (starts.size() != 1 || ends.size() != 1) fail("BOUNDARY", null, null, "流程必须有一个开始和一个结束节点");
            Node start = starts.getFirst(); endId = ends.getFirst().id();
            if (!in(start.id()).isEmpty() || !out(endId).isEmpty()) fail("BOUNDARY_EDGE", null, null, "开始节点不能有输入连线，结束节点不能有输出连线");
            var order = executionOrder(start);
            var inputNode = ir(start, "input", Map.of("type", "COMPONENT", "component", "fieldMap", "config",
                    Map.of("source", inputSource, "direction", "INPUT", "schema", document.inputSchema()), "outputMap", Map.of("value", flowInput())));
            variable(flowInput()); variable(cursor());
            var children = new ArrayList<NodeDefinition>(); children.add(inputNode); children.add(route(start, "next", next(start.id())));
            var after = new HashMap<String, Set<String>>(); after.put(start.id(), Set.of());
            for (Node node : order) {
                if (node.id().equals(start.id()) || node.id().equals(endId) && in(endId).isEmpty()) continue;
                var available = new LinkedHashSet<>(after.get(in(node.id()).getFirst().source()));
                in(node.id()).forEach(e -> available.retainAll(after.get(e.source())));
                if (node.id().equals(endId)) {
                    var outputFields = new LinkedHashMap<String, Object>();
                    outputFields.put("type", "COMPONENT"); outputFields.put("component", resultPath == null ? "flowOutput" : "fieldMap");
                    outputFields.put("config", Map.of("bindings", bindings(node, document.outputSchema(), available), "schema", document.outputSchema(), "direction", "OUTPUT"));
                    if (resultPath != null) { variable(resultPath); outputFields.put("outputMap", Map.of("value", resultPath)); }
                    children.add(ir(node, "output", outputFields));
                } else {
                    var body = step(node, available);
                    // Dispatch is an implementation detail: skipped steps must not appear successful in the business trace.
                    var guard = ir(node, "dispatch", Map.of("type", "IF", "config", Map.of("conditionExpression",
                            Map.of("logic", "RULE", "rule", Map.of("leftPath", "$." + cursor() + ".next", "operator", "EQ", "rightLiteral", node.id()))),
                            "thenBranch", ir(node, "step", Map.of("type", "THEN", "children", body))));
                    nodeMap.remove(guard.id()); children.add(guard);
                }
                after.put(node.id(), Set.copyOf(available));
            }
            return ir(start, "root", Map.of("type", "THEN", "children", children));
        }

        private List<Node> executionOrder(Node start) {
            for (Node node : nodes.values()) {
                String kind = node.kind() == null ? "" : node.kind();
                if (!Set.of("START", "END", "DATA", "COMPONENT", "MAP", "IF", "JUMP").contains(kind) && !(componentRules && Set.of("COLLECTION", "ATOMIC", "SCRIPT", "FOR", "WHILE", "ITERATOR", "SWITCH", "BREAK", "HALT").contains(kind)))
                    fail("NODE_KIND", node.id(), null, "业务流程只支持单步执行、跳转和条件控制");
                if (!node.id().equals(start.id()) && !node.id().equals(endId) && in(node.id()).isEmpty()) fail("UNREACHABLE", node.id(), null, "步骤未连接到流程");
                if (kind.equals("BREAK") && !inLoop) fail("BREAK_SCOPE", node.id(), null, "跳出循环只能放在循环体中");
                if (kind.equals("SWITCH")) {
                    if (node.cases() == null || node.cases().isEmpty() || node.cases().size() > 16 || new HashSet<>(node.cases()).size() != node.cases().size() || node.cases().contains("DEFAULT")) fail("SWITCH_CASES", node.id(), null, "请设置 1 到 16 个不同的分支值");
                    var ports = new HashSet<>(node.cases()); ports.add("DEFAULT");
                    if (out(node.id()).size() != ports.size() || !out(node.id()).stream().map(Edge::port).collect(java.util.stream.Collectors.toSet()).equals(ports)) fail("SWITCH_PORTS", node.id(), null, "请连接所有分支及默认分支");
                } else if (kind.equals("IF")) {
                    var ports = out(node.id()).stream().map(e -> Objects.requireNonNullElse(e.port(), "NEXT")).toList();
                    if (ports.size() != 2 || !new HashSet<>(ports).equals(Set.of("TRUE", "FALSE")))
                        fail("BRANCH_PORT", node.id(), null, "请分别设置满足和不满足条件时的下一步");
                } else if (Set.of("BREAK", "HALT").contains(kind)) {
                    if (!out(node.id()).isEmpty()) fail("TERMINAL_EDGE", node.id(), null, "终止节点不能连接后续步骤");
                } else if (!kind.equals("END")) next(node.id());
            }
            var reachable = new HashSet<String>(); var pending = new ArrayDeque<String>(); pending.add(start.id());
            while (!pending.isEmpty()) {
                String id = pending.removeFirst(); if (!reachable.add(id)) continue;
                out(id).forEach(e -> pending.add(e.target()));
            }
            if (in(endId).isEmpty()) reachable.add(endId);
            if (reachable.size() != nodes.size()) fail("UNREACHABLE", nodes.keySet().stream().filter(id -> !reachable.contains(id)).findFirst().orElse(null), null, "存在未连接或不可达步骤");
            var degree = new HashMap<String, Integer>(); nodes.keySet().forEach(id -> degree.put(id, in(id).size()));
            var ordered = new ArrayList<Node>(); pending.add(start.id()); if (in(endId).isEmpty()) pending.add(endId);
            while (!pending.isEmpty()) {
                String id = pending.removeFirst(); ordered.add(nodes.get(id));
                for (Edge edge : out(id)) if (degree.merge(edge.target(), -1, Integer::sum) == 0) pending.add(edge.target());
            }
            if (ordered.size() != nodes.size()) fail("CONTROL_CYCLE", nodes.keySet().stream().filter(id -> degree.get(id) > 0).findFirst().orElse(null), null, "跳转不能返回已执行步骤，请移除形成循环的连线");
            return ordered;
        }

        private NodeDefinition route(Node node, String suffix, String target) {
            return ir(node, suffix, Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of(
                    "schema", Map.of("type", "object", "properties", Map.of("next", Map.of("type", "string")), "required", List.of("next")),
                    "bindings", Map.of("next", Map.of("kind", "CONSTANT", "value", target))), "outputMap", Map.of("value", cursor())));
        }

        private List<NodeDefinition> step(Node node, Set<String> available) {
            var result = new ArrayList<NodeDefinition>(); String current = node.id();
            switch (node.kind()) {
                    case "ATOMIC" -> atomic(node, available, result);
                    case "SCRIPT" -> script(node, available, result);
                    case "FOR", "WHILE", "ITERATOR" -> loop(node, available, result);
                    case "BREAK" -> { result.add(ir(node, "break", Map.of("type", "BREAK"))); return result; }
                    case "HALT" -> {
                        if (!"FAILED".equals(node.haltStatus())) {
                            if (resultPath != null && !properties(document.outputSchema()).isEmpty()) fail("HALT_OUTPUT", current, null, "循环体中请用跳出循环；成功终止放在组件顶层并绑定公开输出");
                            result.add(ir(node, "haltOutput", Map.of("type", "COMPONENT", "component", "flowOutput", "config", Map.of("bindings", bindings(node, document.outputSchema(), available), "schema", document.outputSchema(), "direction", "OUTPUT"))));
                        }
                        result.add(ir(node, "halt", Map.of("type", "HALT", "haltStatus", "FAILED".equals(node.haltStatus()) ? "FAILURE" : "SUCCESS"))); return result;
                    }
                    case "SWITCH" -> {
                        var selector = reference(node, "selector", node.selector(), available);
                        if (!selector.present() || !"string".equals(type(selector.schema()))) fail("SWITCH_SELECTOR", current, null, "分支选择需要必填文本字段");
                        var cases = new LinkedHashMap<String, NodeDefinition>();
                        for (String key : node.cases()) cases.put(key, route(node, "case" + cases.size(), out(current).stream().filter(e -> key.equals(e.port())).findFirst().orElseThrow().target()));
                        result.add(ir(node, "switch", Map.of("type", "SWITCH", "config", Map.of("selector", Map.of("kind", "PATH", "value", "$." + selector.path())), "cases", cases,
                            "defaultCase", route(node, "default", out(current).stream().filter(e -> "DEFAULT".equals(e.port())).findFirst().orElseThrow().target()))));
                        return result;
                    }
                    case "DATA" -> {
                        if (node.operationCode() == null || node.operationVersion() == null || node.operationVersion() <= 0) fail("OPERATION_REQUIRED", current, null, "请选择数据操作及固定版本");
                        access.requireByCode(ResourceAccessService.Type.OPERATION, node.operationCode(), "datasource:use");
                        com.yicore.engine.dataaccess.DataOperationRepository.Artifact operation;
                        try { operation = operations.require(node.operationCode(), node.operationVersion()); }
                        catch (com.yicore.common.exception.BizException failure) { fail("OPERATION_VERSION", current, null, "数据操作版本不可用"); return List.of(); }
                        String args = "vars.args_" + current; variable(args); variable(outputPath(current));
                        result.add(ir(node, "bindings", Map.of("type", "COMPONENT", "component", "fieldMap", "config",
                                Map.of("bindings", bindings(node, operation.input().definition(), available), "schema", operation.input().definition(), "direction", "INPUT"), "outputMap", Map.of("value", args))));
                        result.add(ir(node, "data", Map.of("type", "COMPONENT", "component", "dataOperation", "config",
                                Map.of("operationCode", operation.code(), "operationVersion", operation.version(), "definitionHash", operation.hash(), "source", args), "outputMap", Map.of("value", outputPath(current)))));
                        schemas.put(current, operation.output().definition()); available.add(current);
                        dependencies.add(Map.of("kind", "DATA_OPERATION", "code", operation.code(), "version", Integer.toString(operation.version()), "hash", operation.hash()));
                    }
                    case "COMPONENT" -> {
                        if (node.componentCode() == null || node.componentVersion() == null || node.componentVersion() <= 0) fail("COMPONENT_REQUIRED", current, null, "请选择组件及固定版本");
                        access.requireByCode(ResourceAccessService.Type.COMPONENT, node.componentCode(), "component:use");
                        try { components.requireAuthoringReference(node.componentCode(), node.componentVersion(), ownerCode); }
                        catch (com.yicore.common.exception.BizException unavailable) { fail("COMPONENT_VERSION", current, null, unavailable.getMessage()); }
                        var component = components.resolve(node.componentCode(), Integer.toString(node.componentVersion()));
                        if (component == null) fail("COMPONENT_VERSION", current, null, "组件版本不可用");
                        String args = "vars.args_" + current;
                        variable(args); variable(outputPath(current));
                        result.add(ir(node, "bindings", Map.of("type", "COMPONENT", "component", "fieldMap", "config",
                                Map.of("bindings", bindings(node, component.contract().input().definition(), available), "schema", component.contract().input().definition(), "direction", "INPUT"), "outputMap", Map.of("value", args))));
                        Map<String, String> inputs = new LinkedHashMap<>();
                        component.contract().input().propertyNames().forEach(field -> inputs.put(field, args + "." + field));
                        result.add(ir(node, "call", Map.of("type", "COMPONENT_REF", "componentRef", Map.of("code", node.componentCode(), "version", Integer.toString(node.componentVersion())),
                                "inputMap", inputs, "outputMap", Map.of("output", outputPath(current)))));
                        schemas.put(current, component.contract().output().definition()); available.add(current);
                        dependencies.add(Map.of("kind", "COMPONENT", "code", node.componentCode(), "version", Integer.toString(node.componentVersion())));
                    }
                    case "COLLECTION" -> {
                        var collection = node.collection();
                        if (collection == null || collection.source() == null) fail("COLLECTION_SOURCE", current, null, "请选择列表来源");
                        var source = reference(node, "source", collection.source(), available);
                        if (!source.present() || nullable(source.schema()) || !"array".equals(type(source.schema())) || !"object".equals(type(object(source.schema().get("items"))))) fail("COLLECTION_TYPE", current, null, "列表来源必须是已提供的对象列表");
                        if (collection.maxItems() < 1 || collection.maxItems() > 1000 || !Set.of("FAIL", "SKIP", "COLLECT").contains(collection.failurePolicy() == null ? "" : collection.failurePolicy())) fail("COLLECTION_POLICY", current, null, "请设置记录上限和错误处理策略");
                        objectSchema(node.outputSchema(), current);
                        var config = new LinkedHashMap<String, Object>();
                        config.put("source", Map.of("kind", "REFERENCE", "path", source.path())); config.put("schema", node.outputSchema());
                        config.put("sourceSchema", source.schema());
                        config.put("maxItems", collection.maxItems()); config.put("failurePolicy", collection.failurePolicy());
                        var previous = itemSchema; var previousPath = itemPath; itemSchema = sensitiveItems(source.schema()); itemPath = "vars.item";
                        config.put("bindings", bindings(node, node.outputSchema(), available));
                        if (node.condition() != null) config.put("conditionExpression", condition(node, node.condition(), available, 0));
                        itemSchema = previous; itemPath = previousPath;
                        var distinct = collection.distinctPaths() == null ? List.<List<String>>of() : collection.distinctPaths();
                        if (distinct.size() > 10) fail("COLLECTION_DISTINCT", current, null, "最多选择 10 个去重字段");
                        for (var path : distinct) {
                            var field = node.outputSchema();
                            if (path == null || path.isEmpty() || path.size() > 16) fail("COLLECTION_DISTINCT", current, null, "去重字段路径无效");
                            for (String part : path) { if (part == null || part.contains(".") || !properties(field).containsKey(part)) fail("COLLECTION_DISTINCT", current, null, "去重字段不存在"); field = object(properties(field).get(part)); }
                            if (Set.of("object", "array").contains(type(field))) fail("COLLECTION_DISTINCT", current, null, "去重字段需要标量值");
                        }
                        config.put("distinctPaths", distinct); variable(outputPath(current));
                        result.add(ir(node, "list", Map.of("type", "COMPONENT", "component", "listProcess", "config", config, "outputMap", Map.of("value", outputPath(current)))));
                        schemas.put(current, collectionOutput(node.outputSchema(), collection.maxItems())); available.add(current);
                    }
                    case "MAP" -> {
                        objectSchema(node.outputSchema(), current); variable(outputPath(current));
                        result.add(ir(node, "map", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("bindings", bindings(node, node.outputSchema(), available),
                                "schema", node.outputSchema(), "direction", "OUTPUT"), "outputMap", Map.of("value", outputPath(current)))));
                        schemas.put(current, node.outputSchema()); available.add(current);
                    }
                    case "IF" -> {
                        var targets = new HashMap<String, String>(); out(current).forEach(e -> targets.put(e.port(), e.target()));
                        result.add(ir(node, "if", Map.of("type", "IF", "config", Map.of("conditionExpression", condition(node, node.condition(), available, 0)),
                                "thenBranch", route(node, "true", targets.get("TRUE")), "elseBranch", route(node, "false", targets.get("FALSE")))));
                        return result;
                    }
                    case "JUMP" -> { /* A jump changes only the next step; it produces no fields. */ }
                    default -> throw new IllegalStateException("Unexpected validated step: " + node.kind());
            }
            result.add(route(node, "next", next(current)));
            return result;
        }

        private void atomic(Node node, Set<String> available, List<NodeDefinition> result) {
            String code = node.capability();
            boolean decisionTable = componentRules && "decisionTable".equals(code);
            if (atomicRegistry == null || code == null || AtomicCapabilities.INTERNAL.contains(code) && !decisionTable
                    || atomicRegistry.find(code).isEmpty()) fail("CAPABILITY_MISSING", node.id(), null, "原子能力未注册或不是公开能力");
            var config = new LinkedHashMap<String, Object>(node.config() == null ? Map.of() : node.config());
            if (decisionTable) {
                try {
                    var definition = DecisionTableRules.parse(config.get("decisionTable"));
                    if (!sameSchema(node.inputSchema(), DecisionTableRules.inputSchema(definition))
                            || !sameSchema(node.outputSchema(), DecisionTableRules.componentOutputSchema(definition)))
                        fail("DECISION_TABLE_SCHEMA", node.id(), null, "决策表输入输出契约与规则定义不匹配");
                } catch (IllegalArgumentException invalid) {
                    fail("DECISION_TABLE", node.id(), null, invalid.getMessage());
                }
            }
            if ("actionTrigger".equals(code)) {
                var action = actions == null ? null : actions.getAction(String.valueOf(config.get("subjectCode")), String.valueOf(config.get("actionCode")));
                if (action == null) fail("ACTION_MISSING", node.id(), null, "请选择已注册的动作");
                config.put("voidReturn", action.isVoidReturn());
                config.put("actionContractHash", action.contractHash());
                config.putIfAbsent("routeStrategy", "ROUND_ROBIN");
                try { com.yicore.engine.gateway.GatewayService.RouteStrategy.valueOf(String.valueOf(config.get("routeStrategy"))); }
                catch (IllegalArgumentException e) { fail("GATEWAY_ROUTE", node.id(), "routeStrategy", "请选择有效的路由策略"); }
                config.putIfAbsent("failOnError", true);
                var submitted = node.inputSchema() == null ? Map.<String, Object>of() : properties(node.inputSchema());
                for (var param : action.getParams()) if (param.isRequired() && (param.getDefaultValue() == null || param.getDefaultValue().isBlank())
                        && !submitted.containsKey(param.getName()) && !(config.get("params") instanceof Map<?, ?> values && values.containsKey(param.getName()))) fail("ACTION_PARAM", node.id(), param.getName(), "必填动作参数未配置");
            }
            if ("varAssign".equals(code)) config.putIfAbsent("targetVar", "result");
            var schema = node.inputSchema() == null ? Map.<String, Object>of("type", "object", "properties", Map.of()) : node.inputSchema();
            objectSchema(schema, node.id()); objectSchema(node.outputSchema(), node.id());
            if (!properties(node.outputSchema()).keySet().equals(Set.of("result"))) fail("ATOMIC_OUTPUT", node.id(), null, "原子能力输出需在 result 字段声明结果类型");
            String args = "vars.args_" + node.id(); variable(args);
            result.add(ir(node, "bindings", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("bindings", bindings(node, schema, available), "schema", schema, "direction", "INPUT"), "outputMap", Map.of("value", args))));
            var inputs = new LinkedHashMap<String, String>();
            properties(schema).keySet().forEach(key -> inputs.put(("actionTrigger".equals(code) ? "params." : "") + key, args + "." + key));
            Object required = atomicRegistry.require(code).contract().configSchema().get("required");
            if (required instanceof List<?> fields) for (Object field : fields) if (!config.containsKey(field) && !properties(schema).containsKey(field)) fail("CAPABILITY_CONFIG", node.id(), String.valueOf(field), "原子能力必填配置未完成");
            if (!decisionTable) access.requireComponent(code, config);
            String raw = "vars.raw_" + node.id();
            variables.add(new VariableDefinition(raw, "json", VariableDirection.LOCAL, false, null, MergePolicy.REJECT, null, null));
            result.add(ir(node, "atomic", Map.of("type", "COMPONENT", "component", code, "config", config, "inputMap", inputs, "outputMap", Map.of("value", raw))));
            projectResult(node, raw, result); schemas.put(node.id(), node.outputSchema()); available.add(node.id());
        }
        private boolean sameSchema(Map<String, Object> actual, Map<String, Object> expected) {
            if (actual == null) return false;
            try {
                return new FieldSchema(actual).definition().equals(new FieldSchema(expected).definition());
            } catch (IllegalArgumentException invalid) { return false; }
        }
        private void script(Node node, Set<String> available, List<NodeDefinition> result) {
            var script = node.script();
            if (script == null || script.code() == null || script.version() == null || !script.version().matches("[1-9][0-9]*") || script.language() == null) fail("SCRIPT_REQUIRED", node.id(), null, "请选择已发布脚本及固定版本");
            access.requireByCode(ResourceAccessService.Type.SCRIPT, script.code(), "script:execute");
            objectSchema(node.inputSchema(), node.id()); objectSchema(node.outputSchema(), node.id());
            if (!properties(node.outputSchema()).keySet().equals(Set.of("result"))) fail("SCRIPT_OUTPUT", node.id(), null, "脚本输出需在 result 字段声明结果类型");
            String args = "vars.args_" + node.id(), raw = "vars.raw_" + node.id(); variable(args); variable(raw);
            result.add(ir(node, "bindings", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("bindings", bindings(node, node.inputSchema(), available), "schema", node.inputSchema(), "direction", "INPUT"), "outputMap", Map.of("value", args))));
            var inputs = new LinkedHashMap<String, String>(); properties(node.inputSchema()).keySet().forEach(key -> inputs.put(key, args + "." + key));
            result.add(ir(node, "script", Map.of("type", "SCRIPT", "language", script.language(), "scriptRef", Map.of("scriptCode", script.code(), "version", script.version(), "functionLibraryVersion", "none"), "inputMap", inputs, "outputMap", Map.of("value", raw))));
            projectResult(node, raw, result); schemas.put(node.id(), node.outputSchema()); available.add(node.id());
        }
        private void projectResult(Node node, String raw, List<NodeDefinition> result) {
            variable(outputPath(node.id()));
            result.add(ir(node, "project", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("schema", node.outputSchema(), "bindings", Map.of("result", Map.of("kind", "REFERENCE", "path", raw))), "outputMap", Map.of("value", outputPath(node.id())))));
        }
        private void loop(Node node, Set<String> available, List<NodeDefinition> result) {
            var loop = node.loop();
            if (loop == null || loop.body() == null || loop.maxIterations() < 1 || loop.maxIterations() > 1000) fail("LOOP_CONFIG", node.id(), null, "请配置循环体与 1 到 1000 次执行上限");
            var input = loop.body().inputSchema(); objectSchema(input, node.id()); objectSchema(loop.body().outputSchema(), node.id());
            String args = "vars.args_" + node.id(), bodyResult = "vars.result_" + node.id(); variable(args);
            result.add(ir(node, "bindings", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("schema", input, "bindings", bindings(node, input, available), "direction", "INPUT"), "outputMap", Map.of("value", args))));
            var fields = new LinkedHashMap<String, Object>(); fields.put("type", node.kind());
            var body = new Reduction(loop.body(), true); body.scope = scope + "_" + node.id(); body.inputSource = args; body.resultPath = bodyResult; body.inLoop = true;
            if ("FOR".equals(node.kind())) {
                if (loop.times() == null) fail("LOOP_TIMES", node.id(), null, "请设置循环次数");
                var countSchema = Map.<String, Object>of("type", "integer", "minimum", 0, "maximum", loop.maxIterations());
                String count = "vars.count_" + node.id(); variable(count);
                result.add(ir(node, "times", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("schema", Map.of("type", "object", "properties", Map.of("times", countSchema), "required", List.of("times")), "bindings", Map.of("times", binding(node, "times", loop.times(), countSchema, available, true))), "outputMap", Map.of("value", count))));
                fields.put("times", "$." + count + ".times");
            } else if ("ITERATOR".equals(node.kind())) {
                var source = reference(node, "source", loop.source(), available);
                if (!source.present() || nullable(source.schema()) || !"array".equals(type(source.schema()))) fail("LOOP_SOURCE", node.id(), null, "请选择必填列表来源");
                var rows = new LinkedHashMap<>(source.schema()); rows.put("maxItems", loop.maxIterations());
                String items = "vars.items_" + node.id(); variable(items);
                result.add(ir(node, "items", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("schema", Map.of("type", "object", "properties", Map.of("items", rows), "required", List.of("items")), "bindings", Map.of("items", Map.of("kind", "REFERENCE", "path", source.path()))), "outputMap", Map.of("value", items))));
                fields.put("iterablePath", "$." + items + ".items"); body.itemSchema = sensitiveItems(source.schema()); body.itemPath = "loop.item";
            } else {
                if (!compatible(loop.body().outputSchema(), input)) fail("LOOP_STATE", node.id(), null, "条件循环输出需符合循环输入状态契约");
                conditionInputSchema = input; conditionInputPath = args;
                fields.put("config", Map.of("conditionExpression", condition(node, node.condition(), Set.of(), 0)));
                conditionInputSchema = null; conditionInputPath = null;
            }
            var output = Map.<String, Object>of("type", "object", "properties", Map.of("items", Map.of("type", "array", "items", loop.body().outputSchema(), "maxItems", loop.maxIterations())), "required", List.of("items"));
            variable(outputPath(node.id()));
            result.add(ir(node, "initial", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("schema", output, "bindings", Map.of("items", Map.of("kind", "CONSTANT", "value", List.of()))), "outputMap", Map.of("value", outputPath(node.id())))));
            var children = new ArrayList<NodeDefinition>();
            children.add(ir(node, "guard", Map.of("type", "COMPONENT", "component", "flowLoopGuard", "config", Map.of("maxIterations", loop.maxIterations()))));
            var bodyRoot = body.build(ownerCode, node.name(), 1);
            children.addAll(bodyRoot.children());
            body.positions.remove(bodyRoot.id()); body.nodeMap.remove(bodyRoot.id());
            variables.addAll(body.variables); positions.putAll(body.positions); nodeMap.putAll(body.nodeMap); schemas.putAll(body.schemas); dependencies.addAll(body.dependencies);
            var collected = new LinkedHashMap<String, Object>(); properties(loop.body().outputSchema()).keySet().forEach(key -> collected.put(key, Map.of("kind", "REFERENCE", "path", bodyResult + "." + key)));
            children.add(ir(node, "collect", Map.of("type", "COMPONENT", "component", "flowLoopResult", "config", Map.of("source", outputPath(node.id()) + ".items", "schema", loop.body().outputSchema(), "bindings", collected, "maxItems", loop.maxIterations()), "outputMap", Map.of("value", outputPath(node.id())))));
            if ("WHILE".equals(node.kind())) children.add(ir(node, "state", Map.of("type", "COMPONENT", "component", "fieldMap", "config", Map.of("source", bodyResult, "schema", input, "direction", "INPUT"), "outputMap", Map.of("value", args))));
            fields.put("body", ir(node, "body", Map.of("type", "THEN", "children", children))); result.add(ir(node, "loop", fields));
            schemas.put(node.id(), output); available.add(node.id());
        }

        private Map<String, Object> bindings(Node node, Map<String, Object> target, Set<String> available) {
            return bindings(node, node.inputs(), target, available, 0);
        }
        private Map<String, Object> bindings(Node node, Map<String, Binding> input, Map<String, Object> target, Set<String> available, int depth) {
            if (depth > 16) fail("BINDING_DEPTH", node.id(), null, "字段构造最多嵌套 16 层");
            var fields = properties(target); var submitted = input == null ? Map.<String, Binding>of() : input;
            if (!fields.keySet().containsAll(submitted.keySet())) fail("UNKNOWN_INPUT", node.id(), null, "包含未声明的输入字段");
            var result = new LinkedHashMap<String, Object>();
            fields.forEach((name, raw) -> {
                var field = object(raw);
                if (Boolean.TRUE.equals(target.get("x-sensitive"))) { field = new LinkedHashMap<>(field); field.put("x-sensitive", true); }
                Binding binding = submitted.get(name);
                if (binding == null) {
                    if (required(target, name) && !field.containsKey("default")) fail("REQUIRED_BINDING", node.id(), name, "必填字段需要绑定或默认值");
                } else result.put(name, binding(node, name, binding, field, available, required(target, name) && !field.containsKey("default"), depth));
            });
            return result;
        }
        private Map<String, Object> binding(Node node, String field, Binding value, Map<String, Object> target, Set<String> available, boolean required) {
            return binding(node, field, value, target, available, required, 0);
        }
        private Map<String, Object> binding(Node node, String field, Binding value, Map<String, Object> target, Set<String> available, boolean required, int depth) {
            var steps = transformSteps(node, field, value.steps(), target, available, depth);
            boolean variableOperand = steps.stream().anyMatch(s -> s.get("operand") instanceof Map<?, ?> operand && !"CONSTANT".equals(operand.get("kind")));
            if ("OBJECT".equals(value.kind())) {
                if (!"object".equals(type(target)) || !steps.isEmpty()) fail("BINDING_OBJECT", node.id(), field, "字段构造需要对象目标，不能附加标量转换");
                return Map.of("kind", "OBJECT", "fields", bindings(node, value.fields(), target, available, depth + 1));
            }
            if ("CONSTANT".equals(value.kind())) {
                try {
                    if (variableOperand) {
                        String kind = value.value() instanceof String ? "string" : value.value() instanceof Number ? "number" : value.value() instanceof Boolean ? "boolean" : value.value() instanceof List<?> ? "array" : "object";
                        if (value.value() == null || !compatible(FlowTransforms.outputSchema(Map.of("type", kind), steps), target)) throw new IllegalArgumentException("常量处理结果类型不匹配");
                    } else new FieldSchema(target).normalizeInput(FlowTransforms.apply(value.value(), steps));
                }
                catch (IllegalArgumentException failure) { fail("BINDING_TYPE", node.id(), field, "常量与字段类型或约束不匹配"); }
                var literal = new LinkedHashMap<String, Object>(); literal.put("kind", "CONSTANT"); literal.put("value", value.value()); addSteps(literal, steps); return literal;
            }
            var source = reference(node, field, value, available);
            if (!preservesSensitivity(source.schema(), target)) fail("SENSITIVE_BINDING", node.id(), field, "敏感来源的目标字段也需标记为敏感；映射或清洗不能移除敏感标记");
            Map<String, Object> processed = source.schema();
            try { processed = FlowTransforms.outputSchema(processed, steps); }
            catch (IllegalArgumentException failure) { fail("TRANSFORM", node.id(), field, failure.getMessage()); }
            if (!preservesSensitivity(processed, target)) fail("SENSITIVE_BINDING", node.id(), field, "取值结果含敏感字段，目标字段也需标记为敏感");
            if (!compatible(processed, target)) fail("BINDING_TYPE", node.id(), field, "处理后的来源类型与目标字段不匹配，请补充转换或空值处理");
            if (!source.present() && required && !value.hasDefault()) fail("BINDING_OPTIONAL", node.id(), field, "来源字段可能缺失，请补充默认值");
            var result = new LinkedHashMap<String, Object>(); result.put("kind", "REFERENCE"); result.put("path", source.path());
            if (value.hasDefault()) {
                try {
                    if (variableOperand) new FieldSchema(source.schema()).normalizeInput(value.defaultValue());
                    else new FieldSchema(target).normalizeInput(FlowTransforms.apply(value.defaultValue(), steps));
                }
                catch (IllegalArgumentException failure) { fail("BINDING_DEFAULT", node.id(), field, "默认值不符合目标字段契约"); }
                result.put("hasDefault", true); result.put("defaultValue", value.defaultValue());
            }
            addSteps(result, steps);
            return result;
        }
        private List<Map<String, Object>> transformSteps(Node node, String field, List<Map<String, Object>> submitted, Map<String, Object> target, Set<String> available, int depth) {
            if (submitted == null) return List.of();
            if (submitted.size() > 16) fail("TRANSFORM", node.id(), field, "每个字段最多 16 个处理步骤");
            var steps = new ArrayList<Map<String, Object>>();
            for (var step : submitted) {
                if (step == null) fail("TRANSFORM", node.id(), field, "处理步骤不能为空");
                if (!FlowTransforms.arithmetic(String.valueOf(step.get("function")))) { steps.add(step); continue; }
                Binding operand;
                try { operand = json.convertValue(step.get("operand"), Binding.class); }
                catch (IllegalArgumentException failure) { fail("TRANSFORM_OPERAND", node.id(), field, "请选择运算参数的固定值或来源字段"); return List.of(); }
                if (operand == null || "OBJECT".equals(operand.kind()) || operand.steps() != null && !operand.steps().isEmpty() || operand.fields() != null && !operand.fields().isEmpty()) fail("TRANSFORM_OPERAND", node.id(), field, "运算参数需为固定数值或数值字段，复杂处理请使用前置映射节点");
                var numeric = new LinkedHashMap<String, Object>(); numeric.put("type", "number");
                if (Boolean.TRUE.equals(target.get("x-sensitive"))) numeric.put("x-sensitive", true);
                var compiled = new LinkedHashMap<>(step); compiled.put("operand", binding(node, field, operand, numeric, available, true, depth + 1)); steps.add(compiled);
            }
            return steps;
        }
        private void addSteps(Map<String, Object> binding, List<Map<String, Object>> steps) {
            if (steps.isEmpty()) return;
            binding.put("steps", steps);
            for (var step : steps) {
                var dependency = Map.of("kind", "TRANSFORM", "code", String.valueOf(step.get("function")), "version", String.valueOf(step.get("version")));
                if (!dependencies.contains(dependency)) dependencies.add(dependency);
            }
        }
        private Reference reference(Node node, String field, Binding binding, Set<String> available) {
            if (binding == null) { fail("BINDING_REQUIRED", node.id(), field, "请选择来源字段"); return null; }
            Map<String, Object> schema; String path;
            if ("INPUT".equals(binding.kind())) { schema = conditionInputSchema == null ? document.inputSchema() : conditionInputSchema; path = conditionInputPath == null ? flowInput() : conditionInputPath; }
            else if ("INDEX".equals(binding.kind()) && inLoop) { schema = Map.of("type", "integer"); path = "loop.index"; }
            else if ("ITEM".equals(binding.kind()) && itemSchema != null) { schema = itemSchema; path = itemPath; }
            else if ("NODE".equals(binding.kind()) && available.contains(binding.nodeId())) { schema = schemas.get(binding.nodeId()); path = outputPath(binding.nodeId()); }
            else { fail("BINDING_UNAVAILABLE", node.id(), field, "来源节点尚未执行或不在当前分支内"); return null; }
            boolean present = true, sensitive = Boolean.TRUE.equals(schema.get("x-sensitive"));
            for (String part : binding.path() == null ? List.<String>of() : binding.path()) {
                if (part == null || part.isBlank() || part.contains(".")) fail("FIELD_PATH", node.id(), field, "字段路径无效");
                if (!"object".equals(type(schema)) || !properties(schema).containsKey(part)) fail("FIELD_MISSING", node.id(), field, "来源字段不存在");
                Map<String, Object> child = object(properties(schema).get(part));
                present &= required(schema, part) || child.containsKey("default");
                if (nullable(schema)) present = false;
                schema = child; sensitive |= Boolean.TRUE.equals(schema.get("x-sensitive")); path += "." + part;
            }
            if (sensitive) { schema = new LinkedHashMap<>(schema); schema.put("x-sensitive", true); }
            return new Reference(path, schema, present);
        }
        private boolean preservesSensitivity(Map<String, Object> source, Map<String, Object> target) {
            if (Boolean.TRUE.equals(target.get("x-sensitive"))) return true;
            if (Boolean.TRUE.equals(source.get("x-sensitive"))) return false;
            if (source.get("items") instanceof Map<?, ?> && target.get("items") instanceof Map<?, ?>
                    && !preservesSensitivity(object(source.get("items")), object(target.get("items")))) return false;
            for (var entry : properties(source).entrySet()) {
                var destination = properties(target).get(entry.getKey());
                if (destination != null && !preservesSensitivity(object(entry.getValue()), object(destination))) return false;
            }
            return true;
        }
        private Map<String, Object> condition(Node node, Condition condition, Set<String> available, int depth) {
            if (condition == null || depth > 16) { fail("CONDITION", node.id(), null, "条件未完成或嵌套过深"); return Map.of(); }
            if (Set.of("AND", "OR", "NOT").contains(condition.logic() == null ? "" : condition.logic())) {
                if (condition.children() == null || condition.children().isEmpty() || "NOT".equals(condition.logic()) && condition.children().size() != 1) fail("CONDITION_GROUP", node.id(), null, "条件组结构无效");
                return Map.of("logic", condition.logic(), "children", condition.children().stream().map(c -> condition(node, c, available, depth + 1)).toList());
            }
            if (!"RULE".equals(condition.logic())) fail("CONDITION_LOGIC", node.id(), null, "请选择条件运算方式");
            var left = reference(node, "condition", condition.left(), available);
            if (condition.left().steps() != null && !condition.left().steps().isEmpty() || condition.right() != null && condition.right().steps() != null && !condition.right().steps().isEmpty()) fail("CONDITION_TRANSFORM", node.id(), null, "请先在映射步骤完成转换，再使用条件判断");
            String op = condition.operator();
            if (!Set.of("EQ", "NE", "GT", "GE", "LT", "LE", "CONTAINS", "STARTS_WITH", "ENDS_WITH", "IS_NULL", "NOT_NULL", "EMPTY", "NOT_EMPTY").contains(op == null ? "" : op)) fail("CONDITION_OPERATOR", node.id(), null, "不支持的条件运算符");
            boolean unary = Set.of("IS_NULL", "NOT_NULL", "EMPTY", "NOT_EMPTY").contains(op);
            if (!unary && !left.present()) fail("CONDITION_OPTIONAL", node.id(), null, "条件来源可能缺失，请先补全字段");
            if (Set.of("GT", "GE", "LT", "LE").contains(op) && !Set.of("number", "integer").contains(type(left.schema()))) fail("CONDITION_TYPE", node.id(), null, "大小比较需要数值字段，请先进行转换");
            if (Set.of("CONTAINS", "STARTS_WITH", "ENDS_WITH").contains(op) && !"string".equals(type(left.schema()))) fail("CONDITION_TYPE", node.id(), null, "请选择文本字段");
            if (Set.of("EMPTY", "NOT_EMPTY").contains(op) && !Set.of("string", "object", "array").contains(type(left.schema()))) fail("CONDITION_TYPE", node.id(), null, "空内容判断需要文本、对象或列表");
            var rule = new LinkedHashMap<String, Object>(); rule.put("leftPath", "$." + left.path()); rule.put("operator", op);
            if (!unary) {
                var right = condition.right();
                if (right == null) fail("CONDITION_RIGHT", node.id(), null, "请填写比较值");
                if ("CONSTANT".equals(right.kind())) {
                    binding(node, "condition", right, left.schema(), available, true); rule.put("rightLiteral", right.value());
                } else {
                    var ref = reference(node, "condition", right, available);
                    if (!ref.present() || !compatible(ref.schema(), left.schema())) fail("CONDITION_TYPE", node.id(), null, "比较字段类型不匹配或可能缺失");
                    rule.put("rightPath", "$." + ref.path());
                }
            }
            return Map.of("logic", "RULE", "rule", rule);
        }
        private NodeDefinition ir(Node owner, String suffix, Map<String, Object> fields) {
            String id = "__flow_" + owner.id() + "_" + suffix;
            var data = new LinkedHashMap<>(fields); data.put("id", id); data.put("name", owner.name());
            positions.put(id, new UiPosition(owner.x(), owner.y())); nodeMap.put(id, owner.id());
            return json.convertValue(data, NodeDefinition.class);
        }
        private void variable(String path) { variables.add(new VariableDefinition(path, "json", com.yicore.runtime.ir.VariableDirection.LOCAL, false, Map.of(), MergePolicy.REJECT, null, null)); }
        private String ownerCode;
        private String next(String node) {
            var edges = out(node);
            if (edges.size() != 1 || edges.getFirst().port() != null && !"NEXT".equals(edges.getFirst().port())) fail("NEXT_EDGE", node, null, "节点需要一条后续连线");
            return edges.getFirst().target();
        }
        private List<Edge> out(String node) { return outgoing.getOrDefault(node, List.of()); }
        private List<Edge> in(String node) { return incoming.getOrDefault(node, List.of()); }
    }
    private static Map<String, Object> sensitiveItems(Map<String, Object> array) {
        var items = new LinkedHashMap<>(object(array.get("items")));
        if (Boolean.TRUE.equals(array.get("x-sensitive"))) items.put("x-sensitive", true);
        return items;
    }
    public static Map<String, Object> collectionOutput(Map<String, Object> item, int maxItems) {
        return Map.of("type", "object", "properties", Map.of("items", Map.of("type", "array", "items", item, "maxItems", maxItems),
                "errors", Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of("index", Map.of("type", "integer"), "code", Map.of("type", "string")), "required", List.of("index", "code")), "maxItems", maxItems),
                "skipped", Map.of("type", "integer")), "required", List.of("items", "errors", "skipped"));
    }
    private record Reference(String path, Map<String, Object> schema, boolean present) { }
    private static String outputPath(String node) { return "vars.node_" + node; }
    private static void objectSchema(Map<String, Object> schema, String node) {
        try {
            var parsed = new FieldSchema(schema);
            if (!parsed.isObject() || parsed.propertyNames().stream().anyMatch(k -> k.contains("."))) throw new IllegalArgumentException();
        } catch (IllegalArgumentException failure) { fail("FIELD_SCHEMA", node, null, "字段契约无效，输入输出应为对象，字段名不含点号"); }
    }
    private static boolean compatible(Map<String, Object> source, Map<String, Object> target) {
        if (nullable(source) && !nullable(target)) return false;
        String a = type(source), b = type(target);
        if (!Objects.equals(a, b) && !("integer".equals(a) && "number".equals(b))) return false;
        if ("array".equals(a)) return compatible(object(source.get("items")), object(target.get("items")));
        if ("object".equals(a)) {
            var from = properties(source); var to = properties(target);
            if (!to.keySet().containsAll(from.keySet())) return false;
            for (String key : to.keySet()) {
                var field = object(to.get(key));
                if (from.containsKey(key) && !compatible(object(from.get(key)), field)) return false;
                if (required(target, key) && !field.containsKey("default") && (!from.containsKey(key) || !required(source, key) && !object(from.get(key)).containsKey("default"))) return false;
            }
        }
        return true;
    }
    private static String type(Map<String, Object> schema) { Object type = schema.get("type"); return type instanceof List<?> list ? list.stream().map(String::valueOf).filter(t -> !"null".equals(t)).findFirst().orElse("") : String.valueOf(type); }
    private static boolean nullable(Map<String, Object> schema) { return schema.get("type") instanceof List<?>; }
    private static boolean required(Map<String, Object> schema, String name) { return schema.get("required") instanceof List<?> list && list.contains(name); }
    private static Map<String, Object> properties(Map<String, Object> schema) { return schema.get("properties") == null ? Map.of() : object(schema.get("properties")); }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) { return (Map<String, Object>) value; }
    private static void fail(String code, String node, String field, String message) { throw new InvalidDocument(code, node, field, message); }
}
