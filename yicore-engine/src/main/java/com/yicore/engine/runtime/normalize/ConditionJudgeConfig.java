/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.condition.ConditionExpression;

import java.util.Objects;

public record ConditionJudgeConfig(ConditionExpression expression) implements ComponentConfig {
    public ConditionJudgeConfig {
        expression = Objects.requireNonNull(expression, "expression");
    }
}
