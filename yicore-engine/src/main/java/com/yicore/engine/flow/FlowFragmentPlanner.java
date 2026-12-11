/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yicore.common.exception.BizException;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.function.Function;
import static com.yicore.engine.flow.FlowDocument.*;

/** Extracts connected regions with one entry and one exit; all cross-boundary data is represented by explicit public fields. */
@Component
public final class FlowFragmentPlanner {
    private final ObjectMapper json;
    private final FlowDocumentCompiler compiler;
    public FlowFragmentPlanner(ObjectMapper json, FlowDocumentCompiler compiler) { this.json = json; this.compiler = compiler; }
    public record Field(String key, String name, String label, Map<String, Object> schema, boolean required, Binding source) { }
    public record View(List<Field> inputs, List<Field> outputs, int nodeCount) { }
    public record Plan(View view, FlowDocument implementation, FlowDocument replacement, String callNodeId) { }
    private record Source(String kind, String node, List<String> path) {
        static Source of(Binding value) { return new Source(value.kind(), value.nodeId(), value.path() == null ? List.of() : value.path()); }
        Binding binding() { return new Binding(kind, null, node, path, false, null, null, null); }
    }

    public Plan plan(FlowDocument document, Set<String> selection, Map<String, String> inputNames, Map<String, String> outputNames, String componentCode, String componentName, String sourceCode) {
        if (selection == null || selection.isEmpty() || selection.size() > 198) throw invalid("请选择要封装的处理节点");
        var compiled = compiler.compile(document, sourceCode, "片段检查", 1);
        var nodes = new LinkedHashMap<String, Node>(); document.nodes().forEach(node -> nodes.put(node.id(), node));
        for (String id : selection) if (!nodes.containsKey(id) || Set.of("START", "END").contains(nodes.get(id).kind())) throw invalid("流程输入和流程输出不能被提取");
        var entries = document.edges().stream().filter(e -> !selection.contains(e.source()) && selection.contains(e.target())).toList();
        var exits = document.edges().stream().filter(e -> selection.contains(e.source()) && !selection.contains(e.target())).toList();
        if (entries.size() != 1 || exits.size() != 1) throw invalid("选区必须有一个控制入口和一个出口，不能截断控制结构");
        var reached = new HashSet<String>(); var pending = new ArrayDeque<String>(); pending.add(entries.getFirst().target());
        while (!pending.isEmpty()) { String id = pending.removeFirst(); if (!selection.contains(id) || !reached.add(id)) continue; document.edges().stream().filter(e -> e.source().equals(id)).forEach(e -> pending.add(e.target())); }
        if (!reached.equals(selection)) throw invalid("选区包含不连续的节点");

        var inputSources = new LinkedHashSet<Source>(); var outputSources = new LinkedHashSet<Source>();
        for (Node node : document.nodes()) visit(node, binding -> {
            if (selection.contains(node.id())) {
                if ("INPUT".equals(binding.kind()) || "NODE".equals(binding.kind()) && !selection.contains(binding.nodeId())) inputSources.add(Source.of(binding));
            } else if ("NODE".equals(binding.kind()) && selection.contains(binding.nodeId())) outputSources.add(Source.of(binding));
            return binding;
        });
        var inputs = fields(inputSources, inputNames, "in", document, compiled, nodes);
        var outputs = fields(outputSources, outputNames, "out", document, compiled, nodes);
        var inputFields = new LinkedHashMap<Source, Field>(); inputs.forEach(field -> inputFields.put(Source.of(field.source()), field));
        var outputFields = new LinkedHashMap<Source, Field>(); outputs.forEach(field -> outputFields.put(Source.of(field.source()), field));
        var nodeIds = new HashSet<>(nodes.keySet());
        String start = nodeId("S", nodeIds), end = nodeId("E", nodeIds), call = nodeId("C", nodeIds);
        var privateNodes = new ArrayList<Node>();
        Node first = nodes.get(entries.getFirst().target()), last = nodes.get(exits.getFirst().source());
        privateNodes.add(node(Map.of("id", start, "name", "组件输入", "kind", "START", "x", first.x(), "y", first.y() - 140)));
        for (Node node : document.nodes()) if (selection.contains(node.id())) privateNodes.add(visit(node, binding -> {
            var field = inputFields.get(Source.of(binding));
            return field == null ? binding : replace(binding, "INPUT", null, List.of(field.name()));
        }));
        var resultBindings = new LinkedHashMap<String, Binding>(); outputs.forEach(field -> resultBindings.put(field.name(), field.source()));
        privateNodes.add(node(Map.of("id", end, "name", "组件输出", "kind", "END", "x", last.x(), "y", last.y() + 140, "inputs", resultBindings)));
        var privateEdges = new ArrayList<>(document.edges().stream().filter(e -> selection.contains(e.source()) && selection.contains(e.target())).toList());
        privateEdges.add(new Edge(id(), start, first.id(), "NEXT")); privateEdges.add(new Edge(id(), last.id(), end, "NEXT"));
        var implementation = new FlowDocument(document.documentVersion(), schema(inputs), schema(outputs), privateNodes, privateEdges, document.limits());
        try { compiler.compileFragment(implementation, sourceCode, "extracted_check", componentName); }
        catch (FlowDocumentCompiler.InvalidDocument failure) { throw invalid("片段无法独立执行：" + failure.diagnostic().message() + "。请包含完整作用域或先增加显式字段映射"); }

        var callInputs = new LinkedHashMap<String, Binding>(); inputs.forEach(field -> callInputs.put(field.name(), field.source()));
        var replacementNodes = new ArrayList<Node>();
        for (Node node : document.nodes()) {
            if (!selection.contains(node.id())) replacementNodes.add(visit(node, binding -> {
                var field = outputFields.get(Source.of(binding));
                return field == null ? binding : replace(binding, "NODE", call, List.of(field.name()));
            }));
            else if (node.id().equals(first.id())) replacementNodes.add(node(Map.of("id", call, "name", componentName, "kind", "COMPONENT", "x", first.x(), "y", first.y(), "componentCode", componentCode, "componentVersion", 1, "inputs", callInputs)));
        }
        var replacementEdges = new ArrayList<Edge>();
        for (Edge edge : document.edges()) {
            if (!selection.contains(edge.source()) && !selection.contains(edge.target())) replacementEdges.add(edge);
            else if (edge.equals(entries.getFirst())) replacementEdges.add(new Edge(edge.id(), edge.source(), call, edge.port()));
            else if (edge.equals(exits.getFirst())) replacementEdges.add(new Edge(edge.id(), call, edge.target(), edge.port()));
        }
        return new Plan(new View(inputs, outputs, selection.size()), implementation,
                new FlowDocument(document.documentVersion(), document.inputSchema(), document.outputSchema(), replacementNodes, replacementEdges, document.limits()), call);
    }
    private List<Field> fields(Set<Source> sources, Map<String, String> aliases, String prefix, FlowDocument document,
            FlowDocumentCompiler.Compilation compiled, Map<String, Node> nodes) {
        if (sources.size() > 100) throw invalid("公开输入或输出超过 100 个字段，请缩小片段");
        var result = new ArrayList<Field>(); var names = new HashSet<String>(); var keys = new HashSet<String>();
        for (Source source : sources) {
            String key = prefix + (result.size() + 1); keys.add(key);
            String suggested = source.path().isEmpty() ? key : source.path().getLast();
            if (!suggested.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || names.contains(suggested)) suggested = key;
            String name = aliases.getOrDefault(key, suggested);
            if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || Set.of("__proto__", "constructor", "prototype").contains(name) || !names.add(name)) throw invalid("公开字段名需要唯一，以字母开头，并只包含字母、数字或下划线");
            var schema = "INPUT".equals(source.kind()) ? document.inputSchema() : compiled.outputSchemas().get(source.node());
            String label = "INPUT".equals(source.kind()) ? "流程输入" : nodes.get(source.node()).name(); boolean required = true;
            for (String part : source.path()) {
                var child = object(object(schema.get("properties")).get(part));
                required &= (schema.get("required") instanceof List<?> list && list.contains(part) || child.containsKey("default")) && !(schema.get("type") instanceof List<?>);
                label += " / " + child.getOrDefault("title", part); schema = child;
            }
            // An absent optional ancestor must stay absent across the component boundary.
            // Carrying a child default here would materialize a value that the original flow never read.
            if (!required && schema.containsKey("default")) { schema = new LinkedHashMap<>(schema); schema.remove("default"); }
            result.add(new Field(key, name, label, schema, required, source.binding()));
        }
        if (!keys.containsAll(aliases.keySet())) throw invalid("字段映射已变化，请重新检查选区");
        return List.copyOf(result);
    }
    private static Map<String, Object> schema(List<Field> fields) {
        var properties = new LinkedHashMap<String, Object>(); fields.forEach(field -> properties.put(field.name(), field.schema()));
        return Map.of("type", "object", "properties", properties, "required", fields.stream().filter(Field::required).map(Field::name).toList(), "additionalProperties", false);
    }
    private Node visit(Node node, Function<Binding, Binding> rewrite) {
        ObjectNode tree = json.valueToTree(node);
        if (tree.get("inputs") instanceof ObjectNode bindings) rewriteFields(bindings, rewrite);
        if (tree.get("condition") instanceof ObjectNode condition) rewriteCondition(condition, rewrite);
        return json.convertValue(tree, Node.class);
    }
    private void rewriteFields(ObjectNode fields, Function<Binding, Binding> rewrite) {
        var names = new ArrayList<String>(); fields.fieldNames().forEachRemaining(names::add);
        for (String name : names) if (fields.get(name) instanceof ObjectNode binding) fields.set(name, rewrite(binding, rewrite));
    }
    private ObjectNode rewrite(ObjectNode binding, Function<Binding, Binding> rewrite) {
        if ("OBJECT".equals(binding.path("kind").asText()) && binding.get("fields") instanceof ObjectNode fields) rewriteFields(fields, rewrite);
        if (binding.path("steps").isArray()) for (var step : binding.path("steps")) {
            if (step instanceof ObjectNode operation && operation.get("operand") instanceof ObjectNode operand) operation.set("operand", rewrite(operand, rewrite));
        }
        return json.valueToTree(rewrite.apply(json.convertValue(binding, Binding.class)));
    }
    private void rewriteCondition(ObjectNode condition, Function<Binding, Binding> rewrite) {
        for (String name : List.of("left", "right")) if (condition.get(name) instanceof ObjectNode binding) condition.set(name, rewrite(binding, rewrite));
        if (condition.path("children").isArray()) condition.path("children").forEach(child -> rewriteCondition((ObjectNode) child, rewrite));
    }
    private static Binding replace(Binding binding, String kind, String nodeId, List<String> path) {
        return new Binding(kind, binding.value(), nodeId, path, binding.hasDefault(), binding.defaultValue(), binding.steps(), binding.fields());
    }
    private Node node(Map<String, Object> fields) { return json.convertValue(fields, Node.class); }
    private static String id() { return "x_" + UUID.randomUUID().toString().replace("-", ""); }
    private static String nodeId(String prefix, Set<String> usedIds) {
        String id;
        do { id = prefix + "_" + String.format("%6s", Long.toString(java.util.concurrent.ThreadLocalRandom.current().nextLong(2176782336L), 36)).replace(' ', '0'); } while (!usedIds.add(id));
        return id;
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) { return (Map<String, Object>) value; }
    private static BizException invalid(String message) { return new BizException(400, message); }
}
