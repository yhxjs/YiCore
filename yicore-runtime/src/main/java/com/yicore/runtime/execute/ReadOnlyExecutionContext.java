/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.context.ExecutionContext;
import com.yicore.runtime.context.ReadOnlyContext;

import java.util.Objects;

final class ReadOnlyExecutionContext implements ReadOnlyContext {
    private final ExecutionContext delegate;

    ReadOnlyExecutionContext(ExecutionContext delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public Object get(String path) {
        return delegate.get(path);
    }

    @Override
    public <T> T get(String path, Class<T> type) {
        return delegate.get(path, type);
    }

    @Override
    public boolean contains(String path) {
        return delegate.contains(path);
    }
}
