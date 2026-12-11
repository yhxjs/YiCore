/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.support;

public interface ExecutionControl {
    void checkpoint();

    long remainingMillis();
}
