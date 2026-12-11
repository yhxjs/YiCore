/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import java.util.Objects;

public final class ComponentNormalizationException extends RuntimeException {
    private final String field;

    public ComponentNormalizationException(String field) {
        this(field, null);
    }

    public ComponentNormalizationException(String field, Throwable cause) {
        super("Invalid component configuration", cause);
        this.field = Objects.requireNonNullElse(field, "config");
    }

    public String field() {
        return field;
    }
}
