/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Validates and owns immutable values crossing the script protocol boundary. */
public final class ProtocolJsonValues {
    public static final int MAX_NESTING_DEPTH = 128;

    private static final String VALUE_MESSAGE =
            "Value must be plain JSON: null, string, boolean, finite number, string-keyed map, or list";
    private static final String CYCLE_MESSAGE = "Plain JSON value contains a cyclic container reference";
    private static final String DEPTH_MESSAGE =
            "Plain JSON value exceeds maximum nesting depth of " + MAX_NESTING_DEPTH;

    private ProtocolJsonValues() {
    }

    public static Object immutableCopy(Object value) {
        return copy(value, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> immutableMapCopy(Map<String, Object> source) {
        ScriptProtocol.requireNonNull(source, "value");
        return (Map<String, Object>) immutableCopy(source);
    }

    private static Object copy(Object value, Set<Object> activeContainers, int depth) {
        if (value == null || value instanceof String || value instanceof Boolean || isFiniteNumber(value)) {
            return value;
        }
        if (!(value instanceof Map<?, ?>) && !(value instanceof List<?>)) {
            throw new IllegalArgumentException(VALUE_MESSAGE);
        }
        if (depth >= MAX_NESTING_DEPTH) {
            throw new IllegalArgumentException(DEPTH_MESSAGE);
        }
        if (!activeContainers.add(value)) {
            throw new IllegalArgumentException(CYCLE_MESSAGE);
        }
        try {
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> result = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException(VALUE_MESSAGE);
                    }
                    result.put(key, copy(entry.getValue(), activeContainers, depth + 1));
                }
                return Collections.unmodifiableMap(result);
            }
            List<?> list = (List<?>) value;
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                result.add(copy(item, activeContainers, depth + 1));
            }
            return Collections.unmodifiableList(result);
        } finally {
            activeContainers.remove(value);
        }
    }

    private static boolean isFiniteNumber(Object value) {
        if (value instanceof Float number) {
            return Float.isFinite(number);
        }
        if (value instanceof Double number) {
            return Double.isFinite(number);
        }
        return value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long
                || value instanceof BigInteger
                || value instanceof BigDecimal;
    }
}
