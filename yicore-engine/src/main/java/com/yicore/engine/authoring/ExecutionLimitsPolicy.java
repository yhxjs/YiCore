/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.authoring;

import com.yicore.runtime.ir.ExecutionLimits;

public record ExecutionLimitsPolicy(
        ExecutionLimits defaults,
        ExecutionLimits hardMax
) {
    public static ExecutionLimitsPolicy canonical() {
        return new ExecutionLimitsPolicy(ExecutionLimits.defaults(), ExecutionLimits.hardMax());
    }
}
