/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.value.PlainJsonValues;

public record VarAssignConfig(Object value) implements ComponentConfig {
    public VarAssignConfig {
        value = PlainJsonValues.immutableCopy(value);
    }
}
