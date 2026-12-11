/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

public record ScriptValidationOutcome(boolean success, String errorCode, String message) {
    public static ScriptValidationOutcome ok() {
        return new ScriptValidationOutcome(true, null, null);
    }

    public static ScriptValidationOutcome failure(String errorCode, String message) {
        return new ScriptValidationOutcome(false, errorCode, message);
    }
}
