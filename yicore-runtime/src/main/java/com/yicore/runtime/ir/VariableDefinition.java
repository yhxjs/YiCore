/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import java.util.List;
import java.util.Map;

public record VariableDefinition(
        String path,
        String type,
        VariableDirection direction,
        boolean required,
        Object defaultValue,
        MergePolicy mergePolicy,
        String customStrategy,
        String description
) {
    public VariableDefinition {
        defaultValue = copyCollection(defaultValue);
        mergePolicy = mergePolicy == null ? MergePolicy.REJECT : mergePolicy;
    }

    private static Object copyCollection(Object value) {
        if (value instanceof Map<?, ?> map) {
            return Map.copyOf(map);
        }
        if (value instanceof List<?> list) {
            return List.copyOf(list);
        }
        return value;
    }
}
