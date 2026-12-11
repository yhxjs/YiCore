/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import java.time.Instant;

public record YcExecutionJobVO(
        String execId,
        String traceId,
        String chainName,
        String status,
        int attemptCount,
        int maxAttempts,
        Instant nextAttemptAt,
        Instant leaseUntil,
        String failureStage,
        String lastErrorCode,
        String lastErrorMessage,
        boolean deadLetter,
        Instant deadLetteredAt,
        Instant startedAt,
        Instant completedAt,
        Instant createTime,
        Instant updateTime) {
}
