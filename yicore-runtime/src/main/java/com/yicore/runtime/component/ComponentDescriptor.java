/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import java.util.Objects;

public record ComponentDescriptor(
        String code,
        ComponentKind kind,
        ComponentContract contract
) {
    public ComponentDescriptor {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        kind = Objects.requireNonNull(kind, "kind");
        contract = Objects.requireNonNull(contract, "contract");
    }
}
