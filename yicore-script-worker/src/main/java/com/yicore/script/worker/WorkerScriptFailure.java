/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import com.yicore.script.api.protocol.ProtocolError;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;

import java.util.Map;
import java.util.Objects;

public final class WorkerScriptFailure extends Exception {
    private final String code;
    private final String stage;

    private WorkerScriptFailure(String code, String stage, String message) {
        super(message, null, false, false);
        this.code = code;
        this.stage = stage;
    }

    public static WorkerScriptFailure compile(Throwable ignored) {
        return new WorkerScriptFailure(
                ScriptProtocolErrorCodes.COMPILE,
                "compile",
                "Script compilation failed"
        );
    }

    public static WorkerScriptFailure runtime(Throwable ignored) {
        return new WorkerScriptFailure(
                ScriptProtocolErrorCodes.RUNTIME,
                "runtime",
                "Script execution failed"
        );
    }

    public static WorkerScriptFailure outputLimit() {
        return new WorkerScriptFailure(
                ScriptProtocolErrorCodes.OUTPUT_LIMIT,
                "output",
                "Script output exceeded limit"
        );
    }

    ProtocolError toProtocolError(String language) {
        return new ProtocolError(
                code,
                getMessage(),
                false,
                Map.of("stage", stage, "language", Objects.requireNonNull(language, "language"))
        );
    }
}
