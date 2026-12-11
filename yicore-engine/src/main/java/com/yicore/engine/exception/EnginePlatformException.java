/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.exception;

import java.util.Objects;

public final class EnginePlatformException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final EngineErrorCode code;

    public EnginePlatformException(EngineErrorCode code, String message) {
        super(message);
        this.code = Objects.requireNonNull(code, "code");
    }

    public EnginePlatformException(EngineErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = Objects.requireNonNull(code, "code");
    }

    public EngineErrorCode code() {
        return code;
    }
}
