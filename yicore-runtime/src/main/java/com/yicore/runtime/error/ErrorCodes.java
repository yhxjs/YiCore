/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.error;

public final class ErrorCodes {
    public static final String COMPILE_SCHEMA = "YC-COMPILE-SCHEMA";
    public static final String COMPILE_REFERENCE = "YC-COMPILE-REFERENCE";
    public static final String COMPILE_CYCLE = "YC-COMPILE-CYCLE";
    public static final String COMPILE_WRITE_CONFLICT = "YC-COMPILE-WRITE-CONFLICT";
    public static final String COMPILE_COMPONENT_DUPLICATE = "YC-COMPILE-COMPONENT-DUPLICATE";

    public static final String RUNTIME_TIMEOUT = "YC-RUNTIME-TIMEOUT";
    public static final String RUNTIME_CANCELLED = "YC-RUNTIME-CANCELLED";
    public static final String RUNTIME_LOOP_LIMIT = "YC-RUNTIME-LOOP-LIMIT";
    public static final String RUNTIME_INPUT_LIMIT = "YC-RUNTIME-INPUT-LIMIT";
    public static final String RUNTIME_NODE_LIMIT = "YC-RUNTIME-NODE-LIMIT";
    public static final String RUNTIME_CONTEXT_LIMIT = "YC-RUNTIME-CONTEXT-LIMIT";
    public static final String RUNTIME_WRITE_CONFLICT = "YC-RUNTIME-WRITE-CONFLICT";
    public static final String RUNTIME_DEPTH_LIMIT = "YC-RUNTIME-DEPTH-LIMIT";
    public static final String RUNTIME_INTERNAL = "YC-RUNTIME-INTERNAL";
    public static final String RUNTIME_CONDITION = "YC-RUNTIME-CONDITION";
    public static final String RUNTIME_LOOP = "YC-RUNTIME-LOOP";
    public static final String RUNTIME_HALTED = "YC-RUNTIME-HALTED";

    public static final String COMPONENT_NOT_FOUND = "YC-COMPONENT-NOT-FOUND";
    public static final String COMPONENT_FAILED = "YC-COMPONENT-FAILED";
    public static final String COMPONENT_ACTION_FAILED = "YC-COMPONENT-ACTION-FAILED";

    public static final String SCRIPT_QUEUE_TIMEOUT = "YC-SCRIPT-QUEUE-TIMEOUT";
    public static final String SCRIPT_WORKER_START = "YC-SCRIPT-WORKER-START";
    public static final String SCRIPT_PROTOCOL = "YC-SCRIPT-PROTOCOL";
    public static final String SCRIPT_COMPILE = "YC-SCRIPT-COMPILE";
    public static final String SCRIPT_RUNTIME = "YC-SCRIPT-RUNTIME";
    public static final String SCRIPT_TIMEOUT = "YC-SCRIPT-TIMEOUT";
    public static final String SCRIPT_OUTPUT_LIMIT = "YC-SCRIPT-OUTPUT-LIMIT";
    public static final String SCRIPT_WORKER_EXIT = "YC-SCRIPT-WORKER-EXIT";

    private ErrorCodes() {
    }
}
