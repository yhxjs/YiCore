/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.error;

public final class ActionExecutionFailure extends ComponentProcessingFailure {
    public ActionExecutionFailure(Throwable cause) {
        super(ComponentFailureKind.EXECUTION, false, cause);
    }
}
