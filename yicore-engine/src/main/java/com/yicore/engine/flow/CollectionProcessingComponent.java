/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.runtime.component.*;
import com.yicore.runtime.condition.*;
import com.yicore.runtime.context.*;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.value.CanonicalJsonSize;
import org.springframework.stereotype.Component;
import java.util.*;

/** Pure, bounded per-record processing; failure policies never repeat an external action. */
@Component
public final class CollectionProcessingComponent implements RuntimeComponent {
    private final ObjectMapper json;
    public CollectionProcessingComponent(ObjectMapper json) { this.json = json; }
    @Override public String code() { return "listProcess"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() {
        return new ComponentContract(Set.of("input", "vars"), Set.of(), Map.of("required", List.of("source", "schema", "bindings", "failurePolicy", "maxItems")));
    }
    @Override public ComponentResult execute(ComponentRequest request) {
        var config = request.config(); String policy = String.valueOf(config.get("failurePolicy"));
        if (!Set.of("FAIL", "SKIP", "COLLECT").contains(policy)) throw new IllegalArgumentException("请选择错误记录策略");
        if (!(config.get("maxItems") instanceof Number max) || max.doubleValue() != max.intValue() || max.intValue() < 1 || max.intValue() > 1000) throw new IllegalArgumentException("列表上限无效");
        Object source = FieldBindingComponent.value(request.input(), object(config.get("source")), 0);
        if (!(source instanceof List<?> input) || input.size() > max.intValue()) throw new IllegalArgumentException("列表来源无效或超过记录上限");
        request.traceData().input(config.get("sourceSchema") instanceof Map<?, ?> sourceSchema ? new FieldSchema(object(sourceSchema)) : null, input);
        var schema = new FieldSchema(object(config.get("schema"))); var bindings = object(config.get("bindings"));
        ConditionExpression filter = config.containsKey("conditionExpression") ? json.convertValue(config.get("conditionExpression"), ConditionExpression.class) : null;
        var evaluator = new ConditionEvaluator(); var result = new ArrayList<Object>(); var errors = new ArrayList<Object>(); var keys = new HashSet<List<Object>>();
        List<List<String>> paths = distinctPaths(config.getOrDefault("distinctPaths", List.of()));
        long bytes = 0;
        for (int index = 0; index < input.size(); index++) {
            check(request);
            var scoped = new ItemContext(request.input(), input.get(index));
            Object mapped;
            try {
                if (filter != null && !evaluator.evaluate(filter, scoped)) continue;
                mapped = schema.projectOutput(FieldBindingComponent.map(scoped, bindings, 0));
            } catch (RuntimeException failure) {
                check(request);
                if (policy.equals("FAIL")) throw new IllegalArgumentException("列表第 " + (index + 1) + " 条记录未通过处理或字段校验");
                if (policy.equals("COLLECT")) errors.add(Map.of("index", index, "code", "RECORD_INVALID"));
                continue;
            }
            if (!paths.isEmpty()) {
                var key = new ArrayList<Object>();
                for (var path : paths) { Object value = ContextPath.parse("row." + String.join(".", path)).get(Map.of("row", mapped)); key.add(value instanceof Number n ? new java.math.BigDecimal(n.toString()).stripTrailingZeros() : value); }
                if (!keys.add(key)) continue;
            }
            bytes += CanonicalJsonSize.utf8Bytes(mapped, request.nodeId());
            if (bytes > 2 * 1024 * 1024) throw new IllegalArgumentException("列表结果超过 2 MiB");
            result.add(mapped);
        }
        check(request);
        var output = Map.of("items", result, "errors", errors, "skipped", input.size() - result.size());
        var traceSchema = new FieldSchema(Map.of("type", "object", "properties", Map.of(
                "items", Map.of("type", "array", "items", schema.definition()),
                "skipped", Map.of("type", "integer"), "errors", Map.of("type", "array", "items", Map.of("type", "object", "properties",
                        Map.of("index", Map.of("type", "integer"), "code", Map.of("type", "string")))))));
        request.traceData().output(traceSchema, output);
        return new ValueResult(output);
    }
    private static List<List<String>> distinctPaths(Object raw) {
        if (!(raw instanceof List<?> paths) || paths.size() > 10) throw new IllegalArgumentException("去重字段无效");
        return paths.stream().map(path -> {
            if (!(path instanceof List<?> parts) || parts.isEmpty() || parts.size() > 16 || parts.stream().anyMatch(p -> !(p instanceof String s) || s.isBlank() || s.contains("."))) throw new IllegalArgumentException("去重路径无效");
            return parts.stream().map(String.class::cast).toList();
        }).toList();
    }
    private static void check(ComponentRequest request) { request.cancellation().throwIfCancelled(request.nodeId()); request.deadline().throwIfExpired(request.nodeId()); }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object raw) { if (!(raw instanceof Map<?, ?> map)) throw new IllegalArgumentException("需要对象配置"); return (Map<String, Object>) map; }
    private record ItemContext(ReadOnlyContext parent, Object item) implements ReadOnlyContext {
        private Map<String, Object> scoped() { var value = new LinkedHashMap<String, Object>(); value.put("item", item); return Map.of("vars", value); }
        private boolean local(String path) { return path.equals("vars.item") || path.startsWith("vars.item."); }
        @Override public Object get(String path) { return local(path) ? ContextPath.parse(path).get(scoped()) : parent.get(path); }
        @Override public <T> T get(String path, Class<T> type) { Object value = get(path); return value == null ? null : type.cast(value); }
        @Override public boolean contains(String path) { return local(path) ? ContextPath.parse(path).contains(scoped()) : parent.contains(path); }
    }
}
