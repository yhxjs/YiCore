/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.value;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Owns and validates values at public runtime protocol boundaries. */
public final class PlainJsonValues {
    /** Maximum number of nested Map, List, or array containers accepted at protocol boundaries. */
    public static final int MAX_NESTING_DEPTH = 128;

    private static final String CYCLE_MESSAGE = "Plain JSON value contains a cyclic container reference";
    private static final String DEPTH_MESSAGE =
            "Plain JSON value exceeds maximum nesting depth of " + MAX_NESTING_DEPTH;

    private PlainJsonValues() {
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> mutableMapCopy(Map<String, Object> source) {
        return (Map<String, Object>) copy(source == null ? Map.of() : source, true);
    }

    public static Object mutableCopy(Object value) {
        return copy(value, true);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> immutableMapCopy(Map<String, Object> source) {
        return (Map<String, Object>) copy(source == null ? Map.of() : source, false);
    }

    /**
     * Owns runtime input while materializing non-List iterables into plain JSON arrays.
     * The per-container bound prevents an unbounded Iterable from hanging execution startup.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> immutableInputCopy(
            Map<String, Object> source,
            int maxIterableItems
    ) {
        if (maxIterableItems <= 0) {
            throw new IllegalArgumentException("maxIterableItems must be greater than zero");
        }
        return (Map<String, Object>) copy(
                source == null ? Map.of() : source,
                Collections.newSetFromMap(new IdentityHashMap<>()),
                0,
                false,
                maxIterableItems
        );
    }

    public static Object immutableCopy(Object value) {
        return copy(value, false);
    }

    private static Object copy(Object value, boolean mutable) {
        return copy(
                value,
                Collections.newSetFromMap(new IdentityHashMap<>()),
                0,
                mutable,
                -1
        );
    }

    private static Object copy(
            Object value,
            Set<Object> activeContainers,
            int depth,
            boolean mutable,
            int maxIterableItems
    ) {
        if (value == null || isJsonScalar(value)) {
            return value;
        }
        if (!(value instanceof Map<?, ?>)
                && !(value instanceof List<?>)
                && !value.getClass().isArray()
                && !(maxIterableItems > 0 && value instanceof Iterable<?>)) {
            throw unsupported();
        }
        if (depth >= MAX_NESTING_DEPTH) {
            throw new IllegalArgumentException(DEPTH_MESSAGE);
        }
        if (!activeContainers.add(value)) {
            throw new IllegalArgumentException(CYCLE_MESSAGE);
        }
        try {
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw unsupported();
                    }
                    copy.put(key, copy(
                            entry.getValue(), activeContainers, depth + 1, mutable, maxIterableItems
                    ));
                }
                return mutable ? copy : Collections.unmodifiableMap(copy);
            }
            if (value instanceof List<?> list) {
                List<Object> copy = new ArrayList<>(list.size());
                for (Object item : list) {
                    copy.add(copy(item, activeContainers, depth + 1, mutable, maxIterableItems));
                }
                return mutable ? copy : Collections.unmodifiableList(copy);
            }
            if (value.getClass().isArray()) {
                int length = Array.getLength(value);
                List<Object> copy = new ArrayList<>(length);
                for (int index = 0; index < length; index++) {
                    copy.add(copy(
                            Array.get(value, index), activeContainers, depth + 1, mutable, maxIterableItems
                    ));
                }
                return mutable ? copy : Collections.unmodifiableList(copy);
            }
            Iterable<?> iterable = (Iterable<?>) value;
            List<Object> copy = new ArrayList<>();
            Iterator<?> iterator = iterable.iterator();
            while (iterator.hasNext()) {
                if (copy.size() >= maxIterableItems) {
                    throw new IterableLimitExceededException();
                }
                copy.add(copy(iterator.next(), activeContainers, depth + 1, mutable, maxIterableItems));
            }
            return mutable ? copy : Collections.unmodifiableList(copy);
        } finally {
            activeContainers.remove(value);
        }
    }

    private static boolean isJsonScalar(Object value) {
        if (value instanceof Float number) {
            return Float.isFinite(number);
        }
        if (value instanceof Double number) {
            return Double.isFinite(number);
        }
        return value instanceof String
                || value instanceof Boolean
                || value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long
                || value instanceof BigInteger
                || value instanceof BigDecimal;
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException(
                "Value must be plain JSON: null, string, boolean, finite number, string-keyed map, list, or array"
        );
    }

    public static final class IterableLimitExceededException extends IllegalArgumentException {
        private IterableLimitExceededException() {
            super("Iterable exceeds the runtime materialization limit");
        }
    }
}
