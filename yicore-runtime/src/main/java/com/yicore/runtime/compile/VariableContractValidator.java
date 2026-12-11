/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class VariableContractValidator {
    private static final Set<String> TYPES = Set.of("string", "number", "boolean", "json", "list");

    private VariableContractValidator() {
    }

    static void validate(
            List<VariableDefinition> variables,
            ContextMergeStrategyRegistry strategies
    ) {
        if (variables == null || strategies == null) {
            throw schema("Variable definitions and merge strategies are required", null);
        }
        Set<String> paths = new HashSet<>();
        for (VariableDefinition variable : variables) {
            if (variable == null || variable.path() == null || variable.path().isBlank()
                    || variable.type() == null || !TYPES.contains(variable.type())
                    || variable.direction() == null || !paths.add(variable.path())) {
                throw schema("Invalid variable definition", null);
            }
            ContextPath path;
            try {
                path = ContextPath.parse(variable.path());
            } catch (IllegalArgumentException exception) {
                throw schema("Invalid variable context path", exception);
            }
            String namespace = switch (variable.direction()) {
                case INPUT -> "input";
                case OUTPUT -> "output";
                case LOCAL -> "vars";
            };
            if (path.size() < 2 || !namespace.equals(path.namespace())) {
                throw schema("Variable direction does not match path namespace", null);
            }
            if (variable.defaultValue() != null) {
                validateMaterializablePath(variable.path(), path.size());
            }
            if (variable.required() && variable.direction() != VariableDirection.INPUT) {
                throw schema("required is only valid for INPUT variables", null);
            }
            validateMergeStrategy(variable, strategies);
            validateDefaultValue(variable);
        }
    }

    private static void validateMergeStrategy(
            VariableDefinition variable,
            ContextMergeStrategyRegistry strategies
    ) {
        boolean custom = variable.mergePolicy() == MergePolicy.CUSTOM;
        String strategyName = variable.customStrategy();
        if (custom) {
            if (strategyName == null || strategyName.isBlank() || !strategies.contains(strategyName)) {
                throw schema("CUSTOM merge strategy is not registered", null);
            }
            return;
        }
        if (strategyName != null) {
            throw schema("customStrategy is only valid for CUSTOM merge policy", null);
        }
    }

    private static void validateDefaultValue(VariableDefinition variable) {
        Object value = variable.defaultValue();
        if (value == null) {
            return;
        }
        boolean matches = switch (variable.type()) {
            case "string" -> value instanceof String;
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            case "list" -> value instanceof List<?>;
            case "json" -> true;
            default -> false;
        };
        if (!matches) {
            throw schema("Variable defaultValue does not match type", null);
        }
        try {
            PlainJsonValues.immutableCopy(value);
        } catch (IllegalArgumentException exception) {
            throw schema("Variable defaultValue must be plain JSON", exception);
        }
    }

    private static void validateMaterializablePath(String path, int depth) {
        ExecutionLimits hardMax = ExecutionLimits.hardMax();
        if (depth > hardMax.maxDepth()) {
            throw schema("Variable path exceeds the maximum depth", null);
        }
        String[] segments = path.split("\\.", -1);
        for (int index = 2; index < segments.length; index++) {
            String segment = segments[index];
            if (!isCanonicalIndex(segment)) {
                continue;
            }
            final int listIndex;
            try {
                listIndex = Integer.parseInt(segment);
            } catch (NumberFormatException exception) {
                throw schema("Variable path contains an oversized list index", exception);
            }
            if (listIndex >= hardMax.maxIterations()) {
                throw schema("Variable path list index exceeds the materialization limit", null);
            }
        }
    }

    private static boolean isCanonicalIndex(String segment) {
        if (segment.equals("0")) {
            return true;
        }
        if (segment.isEmpty() || segment.charAt(0) < '1' || segment.charAt(0) > '9') {
            return false;
        }
        for (int index = 1; index < segment.length(); index++) {
            char character = segment.charAt(index);
            if (character < '0' || character > '9') {
                return false;
            }
        }
        return true;
    }

    private static CompileException schema(String message, Throwable cause) {
        return new CompileException(ErrorCodes.COMPILE_SCHEMA, message, cause);
    }
}
