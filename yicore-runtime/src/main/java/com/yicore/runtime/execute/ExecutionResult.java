/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ExecutionResult(
        String executionId,
        String chainCode,
        String chainVersion,
        ExecutionStatus status,
        Map<String, Object> output,
        ExecutionError error,
        List<TraceEvent> trace,
        long durationMs,
        boolean traceTruncated
) {
    public ExecutionResult {
        executionId = Objects.requireNonNull(executionId, "executionId");
        chainCode = Objects.requireNonNull(chainCode, "chainCode");
        chainVersion = Objects.requireNonNull(chainVersion, "chainVersion");
        status = Objects.requireNonNull(status, "status");
        output = PlainJsonValues.immutableMapCopy(output);
        trace = List.copyOf(Objects.requireNonNullElse(trace, List.of()));
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must not be negative");
        }
    }
}
