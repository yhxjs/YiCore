/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

public interface MutableContext extends ReadOnlyContext {
    void set(String path, Object value);
}
