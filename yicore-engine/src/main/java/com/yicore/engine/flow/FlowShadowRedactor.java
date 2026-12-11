/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Removes sensitive values from already-redacted historical snapshots before a shadow run. */
final class FlowShadowRedactor {
    record Result(Object value, int removedFields) { }

    private FlowShadowRedactor() { }

    static Result remove(Object value, Map<String, Object> schema) {
        if (Boolean.TRUE.equals(schema.get("x-sensitive"))) return new Result(null, 1);
        Object type = schema.get("type");
        if (value instanceof Map<?, ?> values && "object".equals(type)
                && schema.get("properties") instanceof Map<?, ?> rawProperties) {
            var output = new LinkedHashMap<String, Object>();
            int removed = 0;
            for (var entry : values.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !(rawProperties.get(key) instanceof Map<?, ?> rawField)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> field = (Map<String, Object>) rawField;
                if (Boolean.TRUE.equals(field.get("x-sensitive"))) {
                    removed++;
                } else {
                    Result nested = remove(entry.getValue(), field);
                    output.put(key, nested.value());
                    removed += nested.removedFields();
                }
            }
            return new Result(output, removed);
        }
        if (value instanceof List<?> values && schema.get("items") instanceof Map<?, ?> rawItems) {
            @SuppressWarnings("unchecked") Map<String, Object> items = (Map<String, Object>) rawItems;
            var output = new ArrayList<>(values.size());
            int removed = 0;
            for (Object item : values) {
                Result nested = remove(item, items);
                output.add(nested.value());
                removed += nested.removedFields();
            }
            return new Result(java.util.Collections.unmodifiableList(output), removed);
        }
        return new Result(value, 0);
    }
}
