/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import java.util.Objects;

/** Exact immutable script identity used by the runtime registry. */
public record ScriptArtifactKey(String scriptCode, String version) {
    public ScriptArtifactKey {
        scriptCode = requireText(scriptCode, "scriptCode");
        version = requireText(version, "version");
        if (!isExactPositiveInteger(version)) {
            throw new IllegalArgumentException("version must be a positive decimal integer");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private static boolean isExactPositiveInteger(String value) {
        try {
            int number = Integer.parseInt(value);
            return number > 0 && Integer.toString(number).equals(value);
        } catch (NumberFormatException ignored) {
            return false;
        }
    }
}
