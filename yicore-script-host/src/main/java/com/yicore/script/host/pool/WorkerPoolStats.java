/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;

public record WorkerPoolStats(int workers, int idle, int busy, int waiting) {
    public static final WorkerPoolStats EMPTY = new WorkerPoolStats(0, 0, 0, 0);
}
