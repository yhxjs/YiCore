/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import java.time.Instant;
import java.util.Objects;

public record ExecutionFinalizationCommand(
        String traceId,
        boolean success,
        String errorCode,
        String responseJson,
        long lastEventSequence,
        TraceStatus traceStatus,
        Instant completedAt,
        Long componentAuditId
) {
    public ExecutionFinalizationCommand {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId must not be blank");
        }
        if (lastEventSequence < 0) {
            throw new IllegalArgumentException("lastEventSequence must not be negative");
        }
        traceStatus = Objects.requireNonNull(traceStatus, "traceStatus");
        completedAt = Objects.requireNonNull(completedAt, "completedAt");
        if (componentAuditId != null && componentAuditId <= 0) {
            throw new IllegalArgumentException("componentAuditId must be positive");
        }
    }
}
