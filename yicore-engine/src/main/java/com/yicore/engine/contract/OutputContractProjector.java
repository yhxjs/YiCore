/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.contract;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Projects Runtime output to the declared OUTPUT contract and validates types. */
@Component
public final class OutputContractProjector {

    public Map<String, Object> project(CompiledChain chain, Map<String, Object> runtimeOutput) {
        Objects.requireNonNull(chain, "chain");
        return project(chain.variables(), runtimeOutput);
    }

    public Map<String, Object> project(
            List<VariableDefinition> variables, Map<String, Object> runtimeOutput) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("output", PlainJsonValues.mutableMapCopy(runtimeOutput));
        Map<String, Object> projectedRoot = new LinkedHashMap<>();
        projectedRoot.put("output", new LinkedHashMap<String, Object>());
        List<InputContractError> errors = new ArrayList<>();

        for (VariableDefinition variable : variables == null ? List.<VariableDefinition>of() : variables) {
            if (variable == null || variable.direction() != VariableDirection.OUTPUT) {
                continue;
            }
            String path = variable.path();
            try {
                ContextPath contextPath = ContextPath.parse(path);
                if (!"output".equals(contextPath.namespace()) || contextPath.size() < 2) {
                    errors.add(new InputContractError(path, "SCHEMA", "必须位于 output 命名空间"));
                    continue;
                }
                Object value;
                if (contextPath.contains(source)) {
                    value = contextPath.get(source);
                } else if (variable.defaultValue() != null) {
                    value = PlainJsonValues.mutableCopy(variable.defaultValue());
                } else {
                    continue;
                }
                if (!matches(variable.type(), value)) {
                    errors.add(new InputContractError(path, "TYPE", "应为 " + variable.type()));
                    continue;
                }
                contextPath.set(projectedRoot, PlainJsonValues.mutableCopy(value));
            } catch (IllegalArgumentException failure) {
                errors.add(new InputContractError(path, "SCHEMA", "路径或值非法"));
            }
        }
        if (!errors.isEmpty()) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED, buildMessage(errors));
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> output = (Map<String, Object>) projectedRoot.get("output");
        return PlainJsonValues.mutableMapCopy(output);
    }

    private static boolean matches(String type, Object value) {
        if (type == null) return false;
        if (value == null) return "json".equals(type);
        try {
            return switch (type) {
                case "string" -> value instanceof String;
                case "number" -> value instanceof Number
                        && (!(value instanceof Double d) || Double.isFinite(d))
                        && (!(value instanceof Float f) || Float.isFinite(f));
                case "boolean" -> value instanceof Boolean;
                case "list" -> value instanceof List<?>;
                case "json" -> true;
                default -> false;
            } && plain(value);
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    private static boolean plain(Object value) {
        PlainJsonValues.immutableCopy(value);
        return true;
    }

    private static String buildMessage(List<InputContractError> errors) {
        StringBuilder message = new StringBuilder("OUTPUT contract validation failed");
        for (InputContractError error : errors) {
            message.append(": ").append(error.getVarName()).append(' ')
                    .append(error.getMessage());
        }
        return message.toString();
    }
}
