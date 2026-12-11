/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceSink;

import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.Executor;

public record ExecutionOptions(
        String executionId,
        TraceSink traceSink,
        CancellationSource cancellationSource,
        Clock clock,
        Executor executor,
        ExecutionLimits limitsOverride,
        String environmentCode
) {
    public ExecutionOptions(String executionId, TraceSink traceSink, CancellationSource cancellationSource,
            Clock clock, Executor executor, ExecutionLimits limitsOverride) {
        this(executionId, traceSink, cancellationSource, clock, executor, limitsOverride, "production");
    }

    public ExecutionOptions {
        traceSink = Objects.requireNonNull(traceSink, "traceSink");
        cancellationSource = Objects.requireNonNull(cancellationSource, "cancellationSource");
        clock = Objects.requireNonNull(clock, "clock");
        environmentCode = environmentCode == null || environmentCode.isBlank() ? "production" : environmentCode;
        if (!environmentCode.matches("[a-z][a-z0-9_-]{0,31}")) throw new IllegalArgumentException("Invalid environment code");
    }

    public static ExecutionOptions defaults() {
        return new ExecutionOptions(
                null,
                TraceSink.noop(),
                new CancellationSource(),
                Clock.systemUTC(),
                null,
                null,
                "production"
        );
    }

    public CancellationToken cancellationToken() {
        return cancellationSource.token();
    }

    public ExecutionOptions withExecutionId(String executionId) {
        return new ExecutionOptions(
                executionId,
                traceSink,
                cancellationSource,
                clock,
                executor,
                limitsOverride,
                environmentCode
        );
    }
}
