/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Validates INPUT declarations from the immutable compiled chain contract. */
@Component
public final class InputContractValidator {

    private final ObjectMapper objectMapper;

    public InputContractValidator() {
        this(new ObjectMapper());
    }

    @Autowired
    public InputContractValidator(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    /**
     * Validates and owns the input map for one execution. The returned map is the
     * Runtime input namespace, so callers cannot mutate request objects or defaults.
     */
    public Map<String, Object> validateAndNormalize(
            CompiledChain chain, Map<String, Object> params) {
        Objects.requireNonNull(chain, "chain");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("input", PlainJsonValues.mutableMapCopy(params));

        List<InputContractError> errors = new ArrayList<>();
        for (VariableDefinition variable : chain.variables()) {
            if (variable == null || variable.direction() != VariableDirection.INPUT) {
                continue;
            }
            String path = variable.path();
            boolean present;
            Object value;
            try {
                ContextPath contextPath = ContextPath.parse(path);
                if (!"input".equals(contextPath.namespace()) || contextPath.size() < 2) {
                    errors.add(new InputContractError(path, "SCHEMA", "必须位于 input 命名空间"));
                    continue;
                }
                present = contextPath.contains(root);
                value = contextPath.get(root);
                if (!present) {
                    if (variable.required()) {
                        errors.add(new InputContractError(path, "REQUIRED", "必填"));
                    } else if (variable.defaultValue() != null) {
                        contextPath.set(root, PlainJsonValues.mutableCopy(variable.defaultValue()));
                    }
                    continue;
                }
            } catch (IllegalArgumentException failure) {
                errors.add(new InputContractError(path, "SCHEMA", "路径非法"));
                continue;
            }

            if (!matches(variable.type(), value)) {
                errors.add(new InputContractError(path, "TYPE", "应为 " + variable.type()));
            } else {
                try {
                    ContextPath.parse(path).set(root, PlainJsonValues.mutableCopy(value));
                } catch (IllegalArgumentException failure) {
                    errors.add(new InputContractError(path, "TYPE", "不是 plain JSON 值"));
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED, buildMsg(errors));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> input = (Map<String, Object>) root.get("input");
        return PlainJsonValues.mutableMapCopy(input);
    }

    private boolean matches(String type, Object value) {
        if (value == null || type == null) {
            return false;
        }
        return switch (type) {
            case "string" -> value instanceof String;
            case "number" -> value instanceof Number
                    && (!(value instanceof Double d) || Double.isFinite(d))
                    && (!(value instanceof Float f) || Float.isFinite(f));
            case "boolean" -> value instanceof Boolean;
            case "list" -> value instanceof List<?> && isPlain(value);
            case "json" -> isPlain(value);
            default -> false;
        };
    }

    private boolean isPlain(Object value) {
        try {
            PlainJsonValues.immutableCopy(value);
            return true;
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    static String buildMsg(List<InputContractError> errors) {
        StringBuilder message = new StringBuilder("INPUT contract validation failed");
        if (errors == null || errors.isEmpty()) {
            return message.toString();
        }
        message.append(": ");
        for (int index = 0; index < errors.size(); index++) {
            if (index > 0) {
                message.append("; ");
            }
            InputContractError error = errors.get(index);
            message.append(error.getVarName()).append(' ').append(error.getMessage());
        }
        return message.toString();
    }
}
