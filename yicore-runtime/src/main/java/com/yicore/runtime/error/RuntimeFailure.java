/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.error;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public class RuntimeFailure extends RuntimeException {
    private final ExecutionError error;

    public RuntimeFailure(ExecutionError error) {
        super(Objects.requireNonNull(error, "error").message());
        this.error = error;
    }

    public RuntimeFailure(ExecutionError error, Throwable cause) {
        super(Objects.requireNonNull(error, "error").message(), cause);
        this.error = error;
    }

    public RuntimeFailure(String code, String message) {
        this(defaultError(code, message));
    }

    public RuntimeFailure(String code, String message, Throwable cause) {
        this(defaultError(code, message), cause);
    }

    public ExecutionError error() {
        return error;
    }

    public String code() {
        return error.code();
    }

    private static ExecutionError defaultError(String code, String message) {
        return new ExecutionError(code, message, null, null, categoryFor(code), false, Map.of(), List.of());
    }

    private static ErrorCategory categoryFor(String code) {
        if (ErrorCodes.RUNTIME_TIMEOUT.equals(code)) {
            return ErrorCategory.TIMEOUT;
        }
        if (ErrorCodes.RUNTIME_CANCELLED.equals(code)) {
            return ErrorCategory.CANCELLED;
        }
        if (ErrorCodes.RUNTIME_LOOP_LIMIT.equals(code)
                || ErrorCodes.RUNTIME_NODE_LIMIT.equals(code)
                || ErrorCodes.RUNTIME_CONTEXT_LIMIT.equals(code)
                || ErrorCodes.RUNTIME_DEPTH_LIMIT.equals(code)) {
            return ErrorCategory.LIMIT;
        }
        if (ErrorCodes.RUNTIME_CONDITION.equals(code)) {
            return ErrorCategory.CONDITION;
        }
        if (ErrorCodes.RUNTIME_INTERNAL.equals(code)) {
            return ErrorCategory.INTERNAL;
        }
        if (code != null && code.startsWith("YC-COMPILE-")) {
            return ErrorCategory.COMPILE;
        }
        if (code != null && code.startsWith("YC-COMPONENT-")) {
            return ErrorCategory.COMPONENT;
        }
        if (code != null && code.startsWith("YC-SCRIPT-")) {
            return ErrorCategory.SCRIPT;
        }
        return ErrorCategory.RUNTIME;
    }
}
