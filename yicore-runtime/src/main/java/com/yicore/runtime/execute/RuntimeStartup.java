/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.error.RuntimeFailure;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.INTERNAL_MESSAGE;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.internalFailure;
import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;

record RuntimeStartup(String executionId, Instant startedAt, RuntimeFailure failure) {
    static RuntimeStartup create(ExecutionOptions options, Supplier<String> executionIds) {
        String executionId;
        RuntimeFailure startupFailure = null;
        try {
            executionId = options.executionId() == null || options.executionId().isBlank()
                    ? requireExecutionId(executionIds.get())
                    : requireExecutionId(options.executionId());
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            executionId = UUID.randomUUID().toString();
            startupFailure = new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, null), failure);
        }
        Instant startedAt;
        try {
            startedAt = options.clock().instant();
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            startedAt = Instant.EPOCH;
            if (startupFailure == null) {
                startupFailure = new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, null), failure);
            }
        }
        return new RuntimeStartup(executionId, startedAt, startupFailure);
    }

    private static String requireExecutionId(String executionId) {
        if (executionId == null || executionId.isBlank()) {
            throw new IllegalStateException("Execution ID supplier returned a blank value");
        }
        return executionId;
    }
}
