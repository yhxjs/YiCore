/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.component.*;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.value.PlainJsonValues;
import org.springframework.stereotype.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Explicit typed bindings never interpolate text or execute expressions/scripts. */
@Component
public final class FieldBindingComponent implements RuntimeComponent {
    @Override public String code() { return "fieldMap"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() {
        return new ComponentContract(Set.of("input", "vars", "loop"), Set.of(), Map.of("required", java.util.List.of("schema")));
    }
    @Override public ComponentResult execute(ComponentRequest request) {
        request.cancellation().throwIfCancelled(request.nodeId()); request.deadline().throwIfExpired(request.nodeId());
        var schema = new FieldSchema(object(request.config().get("schema")));
        Object value;
        if (request.config().get("source") instanceof String source) value = read(request, source);
        else value = map(request.input(), object(request.config().get("bindings")), 0);
        request.traceData().input(schema, value);
        Object output = "INPUT".equals(request.config().get("direction")) ? schema.normalizeInput(value) : schema.projectOutput(value);
        request.traceData().output(schema, output);
        return new ValueResult(output);
    }
    static Map<String, Object> map(com.yicore.runtime.context.ReadOnlyContext input, Map<String, Object> bindings, int depth) {
        if (depth > 16 || bindings.size() > 100) throw new IllegalArgumentException("Field binding size exceeded");
        var result = new LinkedHashMap<String, Object>();
        bindings.forEach((name, raw) -> { Object value = value(input, object(raw), depth); if (value != Missing.VALUE) result.put(name, value); });
        return result;
    }
    static Object value(com.yicore.runtime.context.ReadOnlyContext input, Map<String, Object> binding, int depth) {
        if (depth > 16) throw new IllegalArgumentException("Field binding depth exceeded");
        Object value;
        if ("CONSTANT".equals(binding.get("kind"))) value = PlainJsonValues.mutableCopy(binding.get("value"));
        else if ("OBJECT".equals(binding.get("kind"))) value = map(input, object(binding.get("fields")), depth + 1);
        else if ("REFERENCE".equals(binding.get("kind")) && binding.get("path") instanceof String path) {
            validatePath(path);
            if (input.contains(path)) value = input.get(path);
            else if (Boolean.TRUE.equals(binding.get("hasDefault"))) value = PlainJsonValues.mutableCopy(binding.get("defaultValue"));
            else return Missing.VALUE;
        } else throw new IllegalArgumentException("Invalid field binding");
        if (binding.get("steps") instanceof java.util.List<?> steps) value = FlowTransforms.apply(value, steps.stream().map(FieldBindingComponent::object).toList(), operand -> value(input, operand, depth + 1));
        return value;
    }
    private enum Missing { VALUE }
    private static Object read(ComponentRequest request, String path) { validatePath(path); return request.input().get(path); }
    private static void validatePath(String path) {
        var parsed = ContextPath.parse(path);
        if (!Set.of("input", "vars", "loop").contains(parsed.namespace())) throw new IllegalArgumentException("Binding must reference input or local output");
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(key -> !(key instanceof String))) throw new IllegalArgumentException("Expected object");
        return (Map<String, Object>) map;
    }
}
