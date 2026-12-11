/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

import com.yicore.runtime.value.PlainJsonValues;

public record ScriptExecutionResult(
        boolean success,
        Object output,
        ScriptExecutionError error
) {
    public ScriptExecutionResult {
        if (success && error != null) {
            throw new IllegalArgumentException("successful result must not contain an error");
        }
        if (!success && error == null) {
            throw new IllegalArgumentException("failed result must contain an error");
        }
        if (!success && output != null) {
            throw new IllegalArgumentException("failed result must not contain output");
        }
        output = PlainJsonValues.immutableCopy(output);
    }
}
