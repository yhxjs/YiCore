/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.support;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExecutionControlTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-07-30T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void runtimeControlPropagatesCancellation() {
        CancellationSource cancellation = new CancellationSource();
        cancellation.cancel("cancelled");
        RuntimeExecutionControl control = new RuntimeExecutionControl(
                "node-1", cancellation.token(), Deadline.unlimited(NOW));

        RuntimeFailure failure = assertThrows(RuntimeFailure.class, control::checkpoint);

        assertEquals(ErrorCodes.RUNTIME_CANCELLED, failure.code());
        assertEquals("node-1", failure.error().nodeId());
    }

    @Test
    void runtimeControlPropagatesDeadlineAndReportsRemainingMillis() {
        CancellationSource cancellation = new CancellationSource();
        RuntimeExecutionControl active = new RuntimeExecutionControl(
                "node-1", cancellation.token(), Deadline.after(Duration.ofMillis(250), NOW));
        RuntimeExecutionControl expired = new RuntimeExecutionControl(
                "node-2", cancellation.token(), Deadline.after(Duration.ZERO, NOW));

        assertEquals(250, active.remainingMillis());
        RuntimeFailure failure = assertThrows(RuntimeFailure.class, expired::checkpoint);
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, failure.code());
    }

}
