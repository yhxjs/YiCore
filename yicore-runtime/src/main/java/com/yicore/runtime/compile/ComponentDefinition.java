/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.ir.IrDocument;
import java.util.Objects;

public record ComponentDefinition(ComponentInvocation contract, IrDocument implementation) {
    public ComponentDefinition {
        Objects.requireNonNull(contract, "contract");
        Objects.requireNonNull(implementation, "implementation");
    }
}
