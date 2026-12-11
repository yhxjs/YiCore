/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.error;

import java.util.Objects;

public class ComponentProcessingFailure extends RuntimeException {
    private final ComponentFailureKind kind;
    private final boolean retryable;

    public ComponentProcessingFailure(ComponentFailureKind kind, boolean retryable, Throwable cause) {
        super("Component processing failed", cause);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.retryable = retryable;
    }

    public ComponentFailureKind kind() {
        return kind;
    }

    public boolean retryable() {
        return retryable;
    }
}
