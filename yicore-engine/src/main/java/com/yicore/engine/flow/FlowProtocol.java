/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.contract.FieldSchema;
import java.util.*;

/** The only authoring wire format. Drafts may be disconnected but cannot be malformed. */
public final class FlowProtocol {
    private FlowProtocol() { }
    public static void require(FlowDocument document) { visit(document, new HashSet<>(), 0); }
    private static void visit(FlowDocument document, Set<String> ids, int depth) {
        if (document == null || !"2.0".equals(document.documentVersion())) throw new IllegalArgumentException("仅支持 JSON 协议 2.0");
        if (depth > 8 || document.nodes() == null || document.edges() == null || document.edges().size() > 600) throw new IllegalArgumentException("画布结构超过限制");
        new FieldSchema(document.inputSchema());
        new FieldSchema(document.outputSchema());
        var local = new HashSet<String>();
        for (var node : document.nodes()) {
            if (node == null || node.id() == null || !node.id().matches("[A-Za-z][A-Za-z0-9_]{0,63}") || !ids.add(node.id()) || ids.size() > 200
                    || !Double.isFinite(node.x()) || !Double.isFinite(node.y()) || node.kind() == null) throw new IllegalArgumentException("节点标识重复、无效或超过 200 个");
            local.add(node.id());
            if (node.inputSchema() != null) new FieldSchema(node.inputSchema());
            if (node.outputSchema() != null) new FieldSchema(node.outputSchema());
            if (node.inputs() != null) node.inputs().values().forEach(binding -> binding(binding, 0));
            binding(node.selector(), 0);
            if (node.collection() != null) binding(node.collection().source(), 0);
            condition(node.condition(), 0);
            if (node.loop() != null) {
                binding(node.loop().times(), 0);
                binding(node.loop().source(), 0);
                visit(node.loop().body(), ids, depth + 1);
            }
        }
        var edges = new HashSet<String>();
        for (var edge : document.edges()) if (edge == null || edge.id() == null || !edges.add(edge.id()) || !local.contains(edge.source()) || !local.contains(edge.target())) throw new IllegalArgumentException("连线标识或端点无效");
    }
    private static void binding(FlowDocument.Binding binding, int depth) {
        if (binding == null) return;
        requireDepth(depth);
        if (binding.fields() != null) binding.fields().values().forEach(child -> binding(child, depth + 1));
        steps(binding.steps(), depth);
    }
    private static void steps(List<?> steps, int depth) {
        if (steps == null) return;
        for (Object raw : steps) {
            Map<String, Object> step = map(raw);
            if (step.containsKey("schema")) new FieldSchema(map(step.get("schema")));
            if (step.containsKey("operand")) bindingMap(step.get("operand"), depth + 1);
        }
    }
    private static void bindingMap(Object raw, int depth) {
        requireDepth(depth);
        Map<String, Object> binding = map(raw);
        if (binding.containsKey("fields")) map(binding.get("fields")).values().forEach(child -> bindingMap(child, depth + 1));
        if (binding.containsKey("steps")) {
            if (!(binding.get("steps") instanceof List<?> values)) throw new IllegalArgumentException("字段变换结构无效");
            steps(values, depth);
        }
    }
    private static void condition(FlowDocument.Condition condition, int depth) {
        if (condition == null) return;
        requireDepth(depth);
        binding(condition.left(), 0);
        binding(condition.right(), 0);
        if (condition.children() != null) condition.children().forEach(child -> condition(child, depth + 1));
    }
    private static void requireDepth(int depth) {
        if (depth > 64) throw new IllegalArgumentException("字段绑定或条件嵌套过深");
    }
    private static Map<String, Object> map(Object raw) {
        if (!(raw instanceof Map<?, ?> value)) throw new IllegalArgumentException("字段契约或绑定结构无效");
        var result = new LinkedHashMap<String, Object>();
        value.forEach((key, item) -> {
            if (!(key instanceof String name)) throw new IllegalArgumentException("字段名称无效");
            result.put(name, item);
        });
        return result;
    }
    public static List<FlowDocument.Node> nodes(FlowDocument document) {
        var result = new ArrayList<FlowDocument.Node>();
        for (var node : document.nodes()) { result.add(node); if (node.loop() != null) result.addAll(nodes(node.loop().body())); }
        return result;
    }
}
