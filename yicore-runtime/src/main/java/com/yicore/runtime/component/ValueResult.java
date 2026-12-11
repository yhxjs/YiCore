/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import com.yicore.runtime.value.PlainJsonValues;

public record ValueResult(Object value) implements ComponentResult {
    public ValueResult {
        value = PlainJsonValues.immutableCopy(value);
    }
}
