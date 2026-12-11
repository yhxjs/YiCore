/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.condition;

import com.yicore.runtime.value.PlainJsonValues;

public record ConditionRule(
        String leftPath,
        ComparisonOperator operator,
        Object rightLiteral,
        String rightPath
) {
    public ConditionRule {
        leftPath = requirePath(leftPath, "leftPath");
        if (operator == null) {
            throw new IllegalArgumentException("operator must not be null");
        }
        rightPath = normalizeOptionalPath(rightPath);
        if (rightPath != null && rightLiteral != null) {
            throw new IllegalArgumentException("rightLiteral and rightPath are mutually exclusive");
        }
        if (!isUnary(operator) && rightPath == null && rightLiteral == null
                && operator != ComparisonOperator.EQ && operator != ComparisonOperator.NE) {
            throw new IllegalArgumentException(operator + " requires a right operand");
        }
        if (isUnary(operator) && (rightLiteral != null || rightPath != null)) {
            throw new IllegalArgumentException(operator + " does not accept a right operand");
        }
        rightLiteral = PlainJsonValues.immutableCopy(rightLiteral);
    }

    private static boolean isUnary(ComparisonOperator operator) {
        return operator == ComparisonOperator.IS_NULL
                || operator == ComparisonOperator.NOT_NULL
                || operator == ComparisonOperator.EMPTY
                || operator == ComparisonOperator.NOT_EMPTY;
    }

    private static String normalizeOptionalPath(String path) {
        return path == null ? null : requirePath(path, "rightPath");
    }

    private static String requirePath(String path, String name) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return path;
    }
}
