/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

public record AsyncExecutionJobView(
        Long execId,
        String traceId,
        ExecutionJobStatus status,
        Boolean success,
        Long durationMs,
        String message,
        boolean idempotentReplay) {
}
