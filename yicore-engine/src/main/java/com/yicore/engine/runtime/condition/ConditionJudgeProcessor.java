/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.condition;

import com.yicore.engine.runtime.normalize.ConditionJudgeConfig;
import com.yicore.runtime.condition.ConditionEvaluator;
import com.yicore.runtime.context.ReadOnlyContext;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
public final class ConditionJudgeProcessor {
    private final ConditionEvaluator evaluator;

    public ConditionJudgeProcessor(ConditionEvaluator evaluator) {
        this.evaluator = Objects.requireNonNull(evaluator, "evaluator");
    }

    public boolean execute(ConditionJudgeConfig config, ReadOnlyContext context) {
        return evaluator.evaluate(
                Objects.requireNonNull(config, "config").expression(),
                Objects.requireNonNull(context, "context")
        );
    }
}
