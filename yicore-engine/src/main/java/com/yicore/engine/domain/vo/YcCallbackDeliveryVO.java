/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import java.time.Instant;

public record YcCallbackDeliveryVO(
        String deliveryId,
        String execId,
        String traceId,
        String source,
        String eventType,
        String status,
        int attemptCount,
        int maxAttempts,
        Instant nextAttemptAt,
        Integer lastHttpStatus,
        String lastErrorCode,
        String lastErrorMessage,
        boolean deadLetter,
        Instant firstAttemptAt,
        Instant completedAt,
        Instant deadLetteredAt,
        Instant createTime,
        Instant updateTime) {
}
