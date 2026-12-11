/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

final class BreakSignal extends ControlSignal {
    private final String loopTargetId;

    BreakSignal(String loopTargetId) {
        super("Break control signal");
        this.loopTargetId = loopTargetId;
    }

    String loopTargetId() {
        return loopTargetId;
    }
}
