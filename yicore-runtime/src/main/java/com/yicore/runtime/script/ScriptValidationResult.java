/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

import com.yicore.runtime.error.ErrorCodes;

public record ScriptValidationResult(
        boolean success,
        ScriptExecutionError error
) {
    public ScriptValidationResult {
        if (success && error != null) {
            throw new IllegalArgumentException("successful validation must not contain an error");
        }
        if (!success && error == null) {
            throw new IllegalArgumentException("failed validation must contain an error");
        }
        if (error != null
                && !ErrorCodes.SCRIPT_COMPILE.equals(error.code())
                && !ErrorCodes.SCRIPT_PROTOCOL.equals(error.code())) {
            throw new IllegalArgumentException(
                    "validation error must be compile or protocol");
        }
    }
}
