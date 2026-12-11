/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import java.util.Set;

public final class ScriptProtocolErrorCodes {
    public static final String QUEUE_TIMEOUT = "YC-SCRIPT-QUEUE-TIMEOUT";
    public static final String WORKER_START = "YC-SCRIPT-WORKER-START";
    public static final String PROTOCOL = "YC-SCRIPT-PROTOCOL";
    public static final String COMPILE = "YC-SCRIPT-COMPILE";
    public static final String RUNTIME = "YC-SCRIPT-RUNTIME";
    public static final String TIMEOUT = "YC-SCRIPT-TIMEOUT";
    public static final String OUTPUT_LIMIT = "YC-SCRIPT-OUTPUT-LIMIT";
    public static final String WORKER_EXIT = "YC-SCRIPT-WORKER-EXIT";

    private static final Set<String> ALL = Set.of(
            QUEUE_TIMEOUT,
            WORKER_START,
            PROTOCOL,
            COMPILE,
            RUNTIME,
            TIMEOUT,
            OUTPUT_LIMIT,
            WORKER_EXIT
    );

    private ScriptProtocolErrorCodes() {
    }

    static boolean isKnown(String code) {
        return ALL.contains(code);
    }
}
