/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.source;

public record ResolvedScript(
        String scriptCode,
        String version,
        String language,
        String script
) {
    public ResolvedScript {
        requireText(scriptCode, "scriptCode");
        requireText(version, "version");
        requireText(language, "language");
        requireText(script, "script");
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
