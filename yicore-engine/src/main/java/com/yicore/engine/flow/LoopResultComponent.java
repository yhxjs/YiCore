/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.component.*;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.value.CanonicalJsonSize;
import org.springframework.stereotype.Component;
import java.util.*;

/** Collects an explicit projection after a successful iteration, within the parent context budget. */
@Component
public final class LoopResultComponent implements RuntimeComponent {
    @Override public String code() { return "flowLoopResult"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() {
        return new ComponentContract(Set.of("vars", "loop"), Set.of(), Map.of("required", List.of("source", "schema", "bindings", "maxItems")));
    }
    @Override public ComponentResult execute(ComponentRequest request) {
        request.cancellation().throwIfCancelled(request.nodeId()); request.deadline().throwIfExpired(request.nodeId());
        var config = request.config();
        if (!(config.get("source") instanceof String path) || !path.startsWith("vars.node_")) throw new IllegalArgumentException("循环结果路径无效");
        if (!(config.get("maxItems") instanceof Number limit) || limit.intValue() < 1 || limit.intValue() > 1000) throw new IllegalArgumentException("循环记录上限无效");
        if (!(request.input().get(path) instanceof List<?> items) || items.size() >= limit.intValue()) throw new IllegalArgumentException("循环结果超过记录上限");
        var schema = new FieldSchema(object(config.get("schema")));
        var result = new ArrayList<Object>(items);
        result.add(schema.projectOutput(FieldBindingComponent.map(request.input(), object(config.get("bindings")), 0)));
        if (CanonicalJsonSize.utf8Bytes(result, request.nodeId()) > 2 * 1024 * 1024) throw new IllegalArgumentException("循环结果超过 2 MiB");
        var output = Map.of("items", result);
        request.traceData().output(new FieldSchema(Map.of("type", "object", "properties",
                Map.of("items", Map.of("type", "array", "items", schema.definition())))), output);
        return new ValueResult(output);
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException("循环配置需要对象"); return (Map<String, Object>) map;
    }
}
