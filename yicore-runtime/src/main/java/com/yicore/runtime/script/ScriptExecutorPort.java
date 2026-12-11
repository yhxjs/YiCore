/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.script;

@FunctionalInterface
public interface ScriptExecutorPort {
    /**
     * Executes a script request, starting {@link ScriptExecutionRequest#timeoutMs()} only after
     * the execution resource has been acquired. If the calling thread is interrupted, the
     * implementation must cancel queued work or forcibly terminate the active Worker, restore
     * the thread's interrupt status, and finish cleanup before returning or throwing.
     */
    ScriptExecutionResult execute(ScriptExecutionRequest request);
}
