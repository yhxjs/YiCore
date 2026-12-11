/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.Map;

public final class ContextSnapshot implements ReadOnlyContext {
    private final Map<String, Object> values;

    public ContextSnapshot(Map<String, Object> values) {
        this.values = PlainJsonValues.immutableMapCopy(values);
    }

    @Override
    public Object get(String path) {
        return ContextPath.parse(path).get(values);
    }

    @Override
    public <T> T get(String path, Class<T> type) {
        if (type == null) {
            throw new IllegalArgumentException("Context value type must not be null");
        }
        Object value = get(path);
        return value == null ? null : type.cast(value);
    }

    @Override
    public boolean contains(String path) {
        return ContextPath.parse(path).contains(values);
    }

    public Map<String, Object> values() {
        return PlainJsonValues.immutableMapCopy(values);
    }

    Map<String, Object> mutableValues() {
        return PlainJsonValues.mutableMapCopy(values);
    }
}
