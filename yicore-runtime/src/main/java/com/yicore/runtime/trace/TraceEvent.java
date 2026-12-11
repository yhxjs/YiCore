/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.value.PlainJsonValues;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

public record TraceEvent(
        long sequence,
        TraceEventType type,
        String executionId,
        String chainCode,
        String chainVersion,
        String nodeId,
        Instant timestamp,
        int attempt,
        long durationMs,
        Map<String, Object> details,
        ExecutionError error
) {
    public TraceEvent {
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must not be negative");
        }
        type = Objects.requireNonNull(type, "type");
        executionId = Objects.requireNonNull(executionId, "executionId");
        timestamp = Objects.requireNonNull(timestamp, "timestamp");
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt must not be negative");
        }
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must not be negative");
        }
        details = PlainJsonValues.immutableMapCopy(details);
    }

    public TraceEvent withSequence(long assignedSequence) {
        return new TraceEvent(
                assignedSequence,
                type,
                executionId,
                chainCode,
                chainVersion,
                nodeId,
                timestamp,
                attempt,
                durationMs,
                details,
                error
        );
    }
}
