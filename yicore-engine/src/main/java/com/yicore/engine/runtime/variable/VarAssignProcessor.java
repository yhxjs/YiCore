/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.variable;

import com.yicore.engine.runtime.normalize.VarAssignConfig;
import com.yicore.engine.runtime.support.ExecutionControl;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
public final class VarAssignProcessor {
    public Object execute(
            VarAssignConfig config,
            ExecutionControl control
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(control, "control");
        control.checkpoint();
        Object value = config.value();
        control.checkpoint();
        return value;
    }
}
