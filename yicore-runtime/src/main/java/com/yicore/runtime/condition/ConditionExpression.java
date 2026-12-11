/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.condition;

import java.util.List;

public record ConditionExpression(
        ConditionLogic logic,
        ConditionRule rule,
        List<ConditionExpression> children
) {
    public ConditionExpression {
        if (logic == null) {
            throw new IllegalArgumentException("logic must not be null");
        }
        children = children == null ? List.of() : List.copyOf(children);
        if (children.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("condition child must not be null");
        }
        switch (logic) {
            case RULE -> {
                if (rule == null || !children.isEmpty()) {
                    throw new IllegalArgumentException("RULE requires one rule and no children");
                }
            }
            case AND, OR -> {
                if (rule != null || children.isEmpty()) {
                    throw new IllegalArgumentException(logic + " requires children and no rule");
                }
            }
            case NOT -> {
                if (rule != null || children.size() != 1) {
                    throw new IllegalArgumentException("NOT requires exactly one child");
                }
            }
        }
    }

    public static ConditionExpression rule(ConditionRule rule) {
        return new ConditionExpression(ConditionLogic.RULE, rule, List.of());
    }

    public static ConditionExpression and(List<ConditionExpression> children) {
        return new ConditionExpression(ConditionLogic.AND, null, children);
    }

    public static ConditionExpression or(List<ConditionExpression> children) {
        return new ConditionExpression(ConditionLogic.OR, null, children);
    }

    public static ConditionExpression not(ConditionExpression child) {
        return not(List.of(child));
    }

    public static ConditionExpression not(List<ConditionExpression> children) {
        return new ConditionExpression(ConditionLogic.NOT, null, children);
    }
}
