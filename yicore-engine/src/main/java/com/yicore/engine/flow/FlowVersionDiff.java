/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yicore.engine.flow.FlowDocument.*;

/** A value-free semantic summary of changes between immutable flow documents. */
public final class FlowVersionDiff {
    private FlowVersionDiff() { }

    public record NodeChange(String id, String change, String beforeKind, String afterKind,
            List<String> changedParts) {
        public NodeChange { changedParts = List.copyOf(changedParts); }
    }
    public record EdgeChange(String id, String change) { }
    public record ContractFieldChange(String path, String change, String beforeType, String afterType,
            boolean beforeRequired, boolean afterRequired, boolean beforeSensitive, boolean afterSensitive) { }
    public record Result(int baseVersion, int targetVersion, boolean inputContractChanged,
            boolean outputContractChanged, boolean limitsChanged, List<NodeChange> nodeChanges,
            List<EdgeChange> edgeChanges, List<ContractFieldChange> inputFieldChanges,
            List<ContractFieldChange> outputFieldChanges) {
        public Result {
            nodeChanges = List.copyOf(nodeChanges);
            edgeChanges = List.copyOf(edgeChanges);
            inputFieldChanges = List.copyOf(inputFieldChanges);
            outputFieldChanges = List.copyOf(outputFieldChanges);
        }
    }

    public static Result compare(int baseVersion, int targetVersion, FlowDocument base, FlowDocument target) {
        Map<String, Node> beforeNodes = nodes(base);
        Map<String, Node> afterNodes = nodes(target);
        var nodeChanges = new ArrayList<NodeChange>();
        var nodeIds = new java.util.TreeSet<String>();
        nodeIds.addAll(beforeNodes.keySet());
        nodeIds.addAll(afterNodes.keySet());
        for (String id : nodeIds) {
            Node before = beforeNodes.get(id), after = afterNodes.get(id);
            if (before == null) nodeChanges.add(new NodeChange(id, "ADDED", null, after.kind(), List.of()));
            else if (after == null) nodeChanges.add(new NodeChange(id, "REMOVED", before.kind(), null, List.of()));
            else if (!semanticNode(before).equals(semanticNode(after))) {
                nodeChanges.add(new NodeChange(id, "UPDATED", before.kind(), after.kind(), changedParts(before, after)));
            }
        }

        Map<String, Edge> beforeEdges = edges(base);
        Map<String, Edge> afterEdges = edges(target);
        var edgeChanges = new ArrayList<EdgeChange>();
        var edgeIds = new java.util.TreeSet<String>();
        edgeIds.addAll(beforeEdges.keySet());
        edgeIds.addAll(afterEdges.keySet());
        for (String id : edgeIds) {
            Edge before = beforeEdges.get(id), after = afterEdges.get(id);
            if (before == null) edgeChanges.add(new EdgeChange(id, "ADDED"));
            else if (after == null) edgeChanges.add(new EdgeChange(id, "REMOVED"));
            else if (!before.equals(after)) edgeChanges.add(new EdgeChange(id, "UPDATED"));
        }

        return new Result(baseVersion, targetVersion,
                !Objects.equals(base.inputSchema(), target.inputSchema()),
                !Objects.equals(base.outputSchema(), target.outputSchema()),
                !Objects.equals(base.limits(), target.limits()), nodeChanges, edgeChanges,
                contractChanges(base.inputSchema(), target.inputSchema()),
                contractChanges(base.outputSchema(), target.outputSchema()));
    }

    private static List<String> changedParts(Node before, Node after) {
        var result = new ArrayList<String>();
        if (!Objects.equals(before.name(), after.name())) result.add("步骤名称");
        if (!Objects.equals(before.kind(), after.kind())) result.add("节点类型");
        if (!Objects.equals(before.componentCode(), after.componentCode())
                || !Objects.equals(before.componentVersion(), after.componentVersion())) result.add("组件及版本");
        if (!Objects.equals(before.inputs(), after.inputs())) result.add("字段映射");
        if (!Objects.equals(before.outputSchema(), after.outputSchema())) result.add("节点输出契约");
        if (!Objects.equals(before.condition(), after.condition())) result.add("判断条件");
        if (!Objects.equals(before.operationCode(), after.operationCode())
                || !Objects.equals(before.operationVersion(), after.operationVersion())) result.add("数据操作及版本");
        if (!Objects.equals(before.collection(), after.collection())) result.add("集合处理");
        if (!Objects.equals(before.capability(), after.capability())) result.add("原子能力");
        if (!Objects.equals(before.config(), after.config())) result.add(
                "decisionTable".equals(before.capability()) || "decisionTable".equals(after.capability())
                        ? "决策表规则" : "能力配置");
        if (!Objects.equals(before.inputSchema(), after.inputSchema())) result.add("节点输入契约");
        if (!Objects.equals(semanticNode(before).loop(), semanticNode(after).loop())) result.add("循环设置");
        if (!Objects.equals(before.script(), after.script())) result.add("脚本内容");
        if (!Objects.equals(before.selector(), after.selector())) result.add("分支选择");
        if (!Objects.equals(before.cases(), after.cases())) result.add("分支路径");
        if (!Objects.equals(before.haltStatus(), after.haltStatus())) result.add("终止状态");
        return List.copyOf(result);
    }

    private static List<ContractFieldChange> contractChanges(Map<String, Object> before, Map<String, Object> after) {
        var result = new ArrayList<ContractFieldChange>();
        compareFields("", before, after, false, false, result);
        return List.copyOf(result);
    }

    private static void compareFields(String parent, Map<String, Object> before, Map<String, Object> after,
            boolean beforeRequired, boolean afterRequired, List<ContractFieldChange> result) {
        Map<String, Object> beforeProperties = object(before.get("properties"));
        Map<String, Object> afterProperties = object(after.get("properties"));
        var names = new java.util.TreeSet<String>();
        names.addAll(beforeProperties.keySet());
        names.addAll(afterProperties.keySet());
        Set<String> beforeRequiredNames = strings(before.get("required"));
        Set<String> afterRequiredNames = strings(after.get("required"));
        for (String name : names) {
            Map<String, Object> left = object(beforeProperties.get(name));
            Map<String, Object> right = object(afterProperties.get(name));
            String path = parent.isEmpty() ? name : parent + "." + name;
            boolean leftRequired = beforeRequiredNames.contains(name);
            boolean rightRequired = afterRequiredNames.contains(name);
            String change = left.isEmpty() ? "ADDED" : right.isEmpty() ? "REMOVED"
                    : !attributes(left).equals(attributes(right)) ? "UPDATED" : null;
            if (change != null) result.add(fieldChange(path, change, left, right, leftRequired, rightRequired));
            if (!left.isEmpty() && !right.isEmpty()) compareFields(path, left, right, leftRequired, rightRequired, result);
        }
        Map<String, Object> beforeItems = object(before.get("items"));
        Map<String, Object> afterItems = object(after.get("items"));
        if (!beforeItems.isEmpty() || !afterItems.isEmpty()) {
            String path = parent.isEmpty() ? "[]" : parent + "[]";
            String change = beforeItems.isEmpty() ? "ADDED" : afterItems.isEmpty() ? "REMOVED"
                    : !attributes(beforeItems).equals(attributes(afterItems)) ? "UPDATED" : null;
            if (change != null) result.add(fieldChange(path, change, beforeItems, afterItems, false, false));
            if (!beforeItems.isEmpty() && !afterItems.isEmpty()) compareFields(path, beforeItems, afterItems, false, false, result);
        }
        if (parent.isEmpty() && !type(before).equals(type(after))) {
            result.add(fieldChange("$", "UPDATED", before, after, beforeRequired, afterRequired));
        }
    }

    private static ContractFieldChange fieldChange(String path, String change, Map<String, Object> before,
            Map<String, Object> after, boolean beforeRequired, boolean afterRequired) {
        return new ContractFieldChange(path, change, typeOrNull(before), typeOrNull(after), beforeRequired,
                afterRequired, Boolean.TRUE.equals(before.get("x-sensitive")), Boolean.TRUE.equals(after.get("x-sensitive")));
    }

    private static Map<String, Object> attributes(Map<String, Object> schema) {
        var result = new LinkedHashMap<>(schema);
        result.keySet().removeAll(List.of("properties", "required", "items"));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static Set<String> strings(Object value) {
        if (!(value instanceof List<?> list)) return Set.of();
        var result = new java.util.HashSet<String>();
        for (Object item : list) if (item instanceof String name) result.add(name);
        return result;
    }

    private static String typeOrNull(Map<String, Object> schema) { return schema.isEmpty() ? null : type(schema); }
    private static String type(Map<String, Object> schema) {
        Object value = schema.get("type");
        return value instanceof List<?> list ? list.stream().map(String::valueOf).sorted().collect(java.util.stream.Collectors.joining(" | "))
                : value == null ? "未知" : String.valueOf(value);
    }

    private static Map<String, Node> nodes(FlowDocument document) {
        Map<String, Node> result = new LinkedHashMap<>();
        collectNodes(document, result);
        return result;
    }

    private static void collectNodes(FlowDocument document, Map<String, Node> result) {
        for (Node node : document.nodes()) {
            result.put(node.id(), node);
            if (node.loop() != null) collectNodes(node.loop().body(), result);
        }
    }

    private static Map<String, Edge> edges(FlowDocument document) {
        Map<String, Edge> result = new LinkedHashMap<>();
        collectEdges(document, "", result);
        return result;
    }

    private static void collectEdges(FlowDocument document, String scope, Map<String, Edge> result) {
        document.edges().stream().sorted(Comparator.comparing(Edge::id)).forEach(edge ->
                result.put(scope + edge.id(), edge));
        for (Node node : document.nodes()) {
            if (node.loop() != null) collectEdges(node.loop().body(), scope + node.id() + "/", result);
        }
    }

    private static Node semanticNode(Node node) {
        Loop loop = node.loop() == null ? null : new Loop(node.loop().times(), node.loop().source(),
                node.loop().maxIterations(), semanticDocument(node.loop().body()));
        return new Node(node.id(), node.name(), node.kind(), 0, 0, node.componentCode(), node.componentVersion(),
                node.inputs(), node.outputSchema(), node.condition(), node.operationCode(), node.operationVersion(),
                node.collection(), node.capability(), node.config(), node.inputSchema(), loop, node.script(),
                node.selector(), node.cases(), node.haltStatus());
    }

    private static FlowDocument semanticDocument(FlowDocument document) {
        List<Node> nodes = document.nodes().stream().map(FlowVersionDiff::semanticNode)
                .sorted(Comparator.comparing(Node::id)).toList();
        List<Edge> edges = document.edges().stream().sorted(Comparator.comparing(Edge::id)).toList();
        return new FlowDocument(document.documentVersion(), document.inputSchema(), document.outputSchema(),
                nodes, edges, document.limits());
    }
}
