/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.condition;

public record SwitchSelector(SelectorKind kind, String value) {
    public SwitchSelector {
        if (kind == null) {
            throw new IllegalArgumentException("selector kind must not be null");
        }
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("selector value must not be blank");
        }
        if (kind == SelectorKind.PATH) {
            com.yicore.runtime.context.SafeContextPath.parse(value);
        }
    }
}
