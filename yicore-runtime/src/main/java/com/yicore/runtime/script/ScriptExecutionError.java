/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record ScriptExecutionError(
        String code,
        String message,
        boolean retryable,
        Map<String, Object> details
) {
    private static final Set<String> STABLE_CODES = Set.of(
            ErrorCodes.SCRIPT_QUEUE_TIMEOUT,
            ErrorCodes.SCRIPT_WORKER_START,
            ErrorCodes.SCRIPT_PROTOCOL,
            ErrorCodes.SCRIPT_COMPILE,
            ErrorCodes.SCRIPT_RUNTIME,
            ErrorCodes.SCRIPT_TIMEOUT,
            ErrorCodes.SCRIPT_OUTPUT_LIMIT,
            ErrorCodes.SCRIPT_WORKER_EXIT
    );

    public ScriptExecutionError {
        if (code == null || !STABLE_CODES.contains(code)) {
            throw new IllegalArgumentException("code must be one of the stable YC-SCRIPT-* error codes");
        }
        message = Objects.requireNonNullElse(message, "");
        details = PlainJsonValues.immutableMapCopy(details);
    }
}
