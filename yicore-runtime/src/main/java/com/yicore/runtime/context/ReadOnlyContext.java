/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

public interface ReadOnlyContext {
    Object get(String path);

    <T> T get(String path, Class<T> type);

    boolean contains(String path);
}
