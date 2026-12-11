/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

public sealed interface ComponentConfig permits VarAssignConfig,
        ConditionJudgeConfig, ActionTriggerConfig {
}
