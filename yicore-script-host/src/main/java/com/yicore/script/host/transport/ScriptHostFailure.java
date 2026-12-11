/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;

import java.util.Map;

public final class ScriptHostFailure extends RuntimeException {
    private static final Map<String, String> MESSAGES = Map.of(
            ScriptProtocolErrorCodes.QUEUE_TIMEOUT, "Worker queue timed out",
            ScriptProtocolErrorCodes.WORKER_START, "Worker failed to start",
            ScriptProtocolErrorCodes.PROTOCOL, "Worker protocol failed",
            ScriptProtocolErrorCodes.TIMEOUT, "Script execution timed out",
            ScriptProtocolErrorCodes.WORKER_EXIT, "Worker exited unexpectedly"
    );

    private final String code;
    private final String stage;
    private final boolean workerReusable;
    private final WorkerState workerState;

    private ScriptHostFailure(String code, String stage, Throwable cause) {
        super(message(code), cause);
        this.code = code;
        this.stage = stage;
        this.workerReusable = false;
        this.workerState = WorkerState.DEAD;
    }

    public String code() {
        return code;
    }

    public String stage() {
        return stage;
    }

    public boolean workerReusable() {
        return workerReusable;
    }

    public WorkerState workerState() {
        return workerState;
    }

    static ScriptHostFailure workerStart(Throwable cause) {
        return new ScriptHostFailure(ScriptProtocolErrorCodes.WORKER_START, "startup", cause);
    }

    static ScriptHostFailure protocol(Throwable cause) {
        return new ScriptHostFailure(ScriptProtocolErrorCodes.PROTOCOL, "protocol", cause);
    }

    static ScriptHostFailure timeout() {
        return new ScriptHostFailure(ScriptProtocolErrorCodes.TIMEOUT, "execution", null);
    }

    static ScriptHostFailure workerExit(Throwable cause) {
        return new ScriptHostFailure(ScriptProtocolErrorCodes.WORKER_EXIT, "execution", cause);
    }

    public static ScriptHostFailure queueTimeout() {
        return new ScriptHostFailure(ScriptProtocolErrorCodes.QUEUE_TIMEOUT, "queue", null);
    }

    private static String message(String code) {
        String message = MESSAGES.get(code);
        if (message == null) {
            throw new IllegalArgumentException("unsupported script host failure code");
        }
        return message;
    }
}
