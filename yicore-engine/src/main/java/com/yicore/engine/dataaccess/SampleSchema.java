/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import java.util.*;

/** Samples are hints only; authors review inferred nullable/required fields before publishing. */
final class SampleSchema {
    private SampleSchema() { }
    static Map<String, Object> infer(Object value) { return infer(value, 0); }
    private static Map<String, Object> infer(Object value, int depth) {
        if (depth > 12) throw ConnectorValues.invalid("样例嵌套超过 12 层，请先缩减样例");
        if (value == null) return unknown("样例只有空值，请确认实际字段类型");
        if (value instanceof Map<?, ?> map) {
            var fields = new LinkedHashMap<String, Object>();
            if (map.size() > 100) throw ConnectorValues.invalid("样例对象最多 100 个字段");
            map.forEach((key, child) -> fields.put(String.valueOf(key), infer(child, depth + 1)));
            return Map.of("type", "object", "properties", fields);
        }
        if (value instanceof List<?> list) {
            if (list.isEmpty()) return Map.of("type", "array", "items", unknown("样例列表为空，请确认元素类型"));
            var item = infer(list.getFirst(), depth + 1);
            for (Object next : list) if (!item.equals(infer(next, depth + 1))) { item = unknown("样例元素结构不一致，请确认元素类型与可选字段"); break; }
            return Map.of("type", "array", "items", item, "maxItems", 1000);
        }
        return Map.of("type", value instanceof Boolean ? "boolean" : value instanceof Number ? "number" : "string");
    }
    private static Map<String, Object> unknown(String description) { return Map.of("type", List.of("string", "null"), "description", description); }

    static void checkBudget(Object value, int depth) {
        if (depth > 16) throw ConnectorValues.invalid("数据嵌套超过 16 层");
        if (value instanceof Map<?, ?> map) {
            if (map.size() > 100) throw ConnectorValues.invalid("数据对象超过 100 个字段");
            map.values().forEach(child -> checkBudget(child, depth + 1));
        } else if (value instanceof List<?> list) {
            if (list.size() > 1000) throw ConnectorValues.invalid("结果超过 1000 条，请收紧查询范围");
            list.forEach(child -> checkBudget(child, depth + 1));
        }
    }
    static Object mask(Object value, Map<String, Object> schema) {
        if (Boolean.TRUE.equals(schema.get("x-sensitive"))) return "[REDACTED]";
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>(); var fields = ConnectorValues.object(schema.getOrDefault("properties", Map.of()));
            map.forEach((key, child) -> result.put(String.valueOf(key), mask(child, ConnectorValues.object(fields.getOrDefault(key, Map.of()))))); return result;
        }
        if (value instanceof List<?> list) return list.stream().map(child -> mask(child, ConnectorValues.object(schema.getOrDefault("items", Map.of())))).toList();
        return value;
    }
}
