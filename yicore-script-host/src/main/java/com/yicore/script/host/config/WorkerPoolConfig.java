/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.config;

public record WorkerPoolConfig(
        int minIdlePerLanguage,
        int maxWorkersPerLanguage,
        int maxQueueSizePerLanguage,
        long queueTimeoutMs,
        long workerStartupTimeoutMs,
        int workerMaxExecutions,
        long workerMaxLifetimeMs,
        long workerIdleTimeoutMs,
        long workerKillWaitMs,
        long shutdownGraceMs,
        long maxScriptBytes,
        long maxInputBytes,
        long maxOutputBytes,
        int maxProtocolLineBytes,
        int maxStderrBytesPerRequest,
        long maxExecutionTimeoutMs
) {
    private static final long MAX_KILL_WAIT_MS = 5_000;

    public WorkerPoolConfig {
        requirePositive(minIdlePerLanguage, "minIdlePerLanguage");
        requirePositive(maxWorkersPerLanguage, "maxWorkersPerLanguage");
        requirePositive(maxQueueSizePerLanguage, "maxQueueSizePerLanguage");
        requirePositive(queueTimeoutMs, "queueTimeoutMs");
        requirePositive(workerStartupTimeoutMs, "workerStartupTimeoutMs");
        requirePositive(workerMaxExecutions, "workerMaxExecutions");
        requirePositive(workerMaxLifetimeMs, "workerMaxLifetimeMs");
        requirePositive(workerIdleTimeoutMs, "workerIdleTimeoutMs");
        requirePositive(workerKillWaitMs, "workerKillWaitMs");
        requirePositive(shutdownGraceMs, "shutdownGraceMs");
        requirePositive(maxScriptBytes, "maxScriptBytes");
        requirePositive(maxInputBytes, "maxInputBytes");
        requirePositive(maxOutputBytes, "maxOutputBytes");
        requirePositive(maxProtocolLineBytes, "maxProtocolLineBytes");
        requirePositive(maxStderrBytesPerRequest, "maxStderrBytesPerRequest");
        requirePositive(maxExecutionTimeoutMs, "maxExecutionTimeoutMs");
        if (minIdlePerLanguage > maxWorkersPerLanguage) {
            throw new IllegalArgumentException(
                    "minIdlePerLanguage must not exceed maxWorkersPerLanguage");
        }
        if (workerKillWaitMs > MAX_KILL_WAIT_MS) {
            throw new IllegalArgumentException("workerKillWaitMs must not exceed 5000");
        }
    }

    public static WorkerPoolConfig defaults() {
        return new WorkerPoolConfig(
                1,
                4,
                64,
                5_000,
                5_000,
                100,
                600_000,
                60_000,
                5_000,
                5_000,
                262_144,
                1_048_576,
                1_048_576,
                2_097_152,
                65_536,
                300_000
        );
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
    }
}
