/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.error;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ExecutionError(
        String code,
        String message,
        String nodeId,
        String componentCode,
        ErrorCategory category,
        boolean retryable,
        Map<String, Object> details,
        List<ExecutionError> suppressedErrors
) {
    public ExecutionError {
        code = requireText(code, "code");
        message = Objects.requireNonNullElse(message, "");
        category = Objects.requireNonNull(category, "category");
        details = PlainJsonValues.immutableMapCopy(details);
        suppressedErrors = List.copyOf(Objects.requireNonNullElse(suppressedErrors, List.of()));
    }

    public ExecutionError(String code, String message, ErrorCategory category) {
        this(code, message, null, null, category, false, Map.of(), List.of());
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
