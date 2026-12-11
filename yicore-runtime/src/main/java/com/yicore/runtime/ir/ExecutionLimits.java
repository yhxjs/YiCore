/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import java.time.Duration;

public record ExecutionLimits(
        long timeoutMs,
        int maxIterations,
        int maxParallelism,
        int maxDepth,
        int maxNodeExecutions,
        long maxContextBytes
) {
    private static final long DEFAULT_TIMEOUT_MS = 30_000L;
    private static final int DEFAULT_MAX_ITERATIONS = 1_000;
    private static final int DEFAULT_MAX_PARALLELISM = 16;
    private static final int DEFAULT_MAX_DEPTH = 32;
    private static final int DEFAULT_MAX_NODE_EXECUTIONS = 10_000;
    private static final long DEFAULT_MAX_CONTEXT_BYTES = 10L * 1024 * 1024;

    private static final long HARD_MAX_TIMEOUT_MS = 10L * 60 * 1_000;
    private static final int HARD_MAX_ITERATIONS = 100_000;
    private static final int HARD_MAX_PARALLELISM = 128;
    private static final int HARD_MAX_DEPTH = 128;
    private static final int HARD_MAX_NODE_EXECUTIONS = 1_000_000;
    private static final long HARD_MAX_CONTEXT_BYTES = 100L * 1024 * 1024;

    public ExecutionLimits(
            Duration timeout,
            int maxIterations,
            int maxParallelism,
            int maxDepth,
            int maxNodeExecutions,
            long maxContextBytes
    ) {
        this(timeout.toMillis(), maxIterations, maxParallelism, maxDepth, maxNodeExecutions, maxContextBytes);
    }

    public static ExecutionLimits defaults() {
        return new ExecutionLimits(
                DEFAULT_TIMEOUT_MS,
                DEFAULT_MAX_ITERATIONS,
                DEFAULT_MAX_PARALLELISM,
                DEFAULT_MAX_DEPTH,
                DEFAULT_MAX_NODE_EXECUTIONS,
                DEFAULT_MAX_CONTEXT_BYTES
        );
    }

    public static ExecutionLimits hardMax() {
        return new ExecutionLimits(
                HARD_MAX_TIMEOUT_MS,
                HARD_MAX_ITERATIONS,
                HARD_MAX_PARALLELISM,
                HARD_MAX_DEPTH,
                HARD_MAX_NODE_EXECUTIONS,
                HARD_MAX_CONTEXT_BYTES
        );
    }

    public Duration timeout() {
        return Duration.ofMillis(timeoutMs);
    }
}
