/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.runtime.ir.ExecutionLimits;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.Semaphore;

/** Creates isolated database trace sessions for Runtime executions. */
@Component
public final class DatabaseTraceSink {
    private final YcExecStepMapper steps;
    private final TraceDetailSanitizer sanitizer;
    private final int writeBatchSize;
    private final Semaphore writePermits;

    @Autowired
    public DatabaseTraceSink(YcExecStepMapper steps, ObjectMapper json,
                             TraceWorkspaceProperties traceProperties) {
        this(steps, new TraceDetailSanitizer(json), traceProperties);
    }

    DatabaseTraceSink(YcExecStepMapper steps, TraceDetailSanitizer sanitizer,
                      TraceWorkspaceProperties traceProperties) {
        this.steps = Objects.requireNonNull(steps, "steps");
        this.sanitizer = Objects.requireNonNull(sanitizer, "sanitizer");
        Objects.requireNonNull(traceProperties, "traceProperties");
        this.writeBatchSize = traceProperties.getWriteBatchSize();
        this.writePermits = new Semaphore(traceProperties.getMaxConcurrentWrites());
    }

    public TraceSession open(long execId, String traceId) {
        return new TraceSession(execId, traceId, steps, sanitizer,
                ExecutionLimits.defaults().timeoutMs(), writeBatchSize, writePermits);
    }

    public TraceSession open(long execId, String traceId, long timeoutMs) {
        return new TraceSession(execId, traceId, steps, sanitizer, timeoutMs,
                writeBatchSize, writePermits);
    }

    TraceSession open(long execId, String traceId, long timeoutMs, int writeBatchSize) {
        return new TraceSession(execId, traceId, steps, sanitizer, timeoutMs,
                writeBatchSize, writePermits);
    }
}
