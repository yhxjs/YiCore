/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.context.ReadOnlyContext;
import com.yicore.runtime.value.PlainJsonValues;
import com.yicore.runtime.trace.NodeDataCapture;

import java.util.Map;
import java.util.Objects;

public record ComponentRequest(
        String nodeId,
        ReadOnlyContext input,
        MutableContext vars,
        Map<String, Object> config,
        CancellationToken cancellation,
        Deadline deadline,
        String executionId,
        int attempt,
        ExecutionResources resources,
        NodeDataCapture traceData
) {
    public ComponentRequest {
        nodeId = requireText(nodeId, "nodeId");
        input = Objects.requireNonNull(input, "input");
        vars = Objects.requireNonNull(vars, "vars");
        config = PlainJsonValues.immutableMapCopy(config);
        cancellation = Objects.requireNonNull(cancellation, "cancellation");
        deadline = Objects.requireNonNull(deadline, "deadline");
        executionId = requireText(executionId, "executionId");
        resources = Objects.requireNonNull(resources, "resources");
        traceData = Objects.requireNonNull(traceData, "traceData");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be greater than zero");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
