/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

public record ScriptValidationRequest(
        String requestId,
        String language,
        String scriptCode,
        String version,
        String source
) {
    public ScriptValidationRequest {
        requestId = requireText(requestId, "requestId");
        language = requireText(language, "language");
        scriptCode = requireText(scriptCode, "scriptCode");
        version = requireText(version, "version");
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
