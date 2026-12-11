/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.Map;

public record ScriptExecutionRequest(
        String requestId,
        String executionId,
        String nodeId,
        String language,
        String scriptCode,
        String version,
        Map<String, Object> input,
        long timeoutMs,
        long maxOutputBytes
) {
    public ScriptExecutionRequest {
        requestId = requireText(requestId, "requestId");
        executionId = requireText(executionId, "executionId");
        nodeId = requireText(nodeId, "nodeId");
        language = requireText(language, "language");
        scriptCode = requireText(scriptCode, "scriptCode");
        version = requireText(version, "version");
        input = PlainJsonValues.immutableMapCopy(input);
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be greater than zero");
        }
        if (maxOutputBytes <= 0) {
            throw new IllegalArgumentException("maxOutputBytes must be greater than zero");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
