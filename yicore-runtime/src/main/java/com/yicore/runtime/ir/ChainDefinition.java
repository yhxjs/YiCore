/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import java.util.List;

public record ChainDefinition(
        String code,
        String name,
        String version,
        NodeDefinition root,
        List<VariableDefinition> variables
) {
    public ChainDefinition {
        variables = variables == null ? List.of() : List.copyOf(variables);
    }
}
