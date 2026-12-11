/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.error.ExecutionError;

import java.util.ArrayList;
import java.util.List;

sealed abstract class ControlSignal extends RuntimeException permits BreakSignal, HaltSignal {
    private final List<ExecutionError> suppressedErrors = new ArrayList<>();

    ControlSignal(String message) {
        super(message, null, false, false);
    }

    final void suppress(ExecutionError error) {
        suppressedErrors.add(error);
    }

    final List<ExecutionError> suppressedErrors() {
        return List.copyOf(suppressedErrors);
    }
}
