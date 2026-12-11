/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.error;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
public final class RuntimeComponentFailureMapper {

    public RuntimeFailure map(
            String nodeId,
            String componentCode,
            ComponentProcessingFailure failure
    ) {
        Objects.requireNonNull(failure, "failure");
        boolean action = failure instanceof ActionExecutionFailure;
        String code = action ? ErrorCodes.COMPONENT_ACTION_FAILED : ErrorCodes.COMPONENT_FAILED;
        String message = action ? "Action execution failed" : "Component execution failed";
        return new RuntimeFailure(new ExecutionError(
                code,
                message,
                requireText(nodeId, "nodeId"),
                requireText(componentCode, "componentCode"),
                ErrorCategory.COMPONENT,
                !action && failure.retryable(),
                Map.of(),
                List.of()
        ), failure);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
