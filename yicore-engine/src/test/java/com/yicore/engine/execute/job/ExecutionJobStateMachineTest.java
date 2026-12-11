/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import org.junit.jupiter.api.Test;

import static com.yicore.engine.execute.job.ExecutionJobStatus.CANCELLED;
import static com.yicore.engine.execute.job.ExecutionJobStatus.FAILED;
import static com.yicore.engine.execute.job.ExecutionJobStatus.INDETERMINATE;
import static com.yicore.engine.execute.job.ExecutionJobStatus.QUEUED;
import static com.yicore.engine.execute.job.ExecutionJobStatus.RUNNING;
import static com.yicore.engine.execute.job.ExecutionJobStatus.SUCCEEDED;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExecutionJobStateMachineTest {

    private final ExecutionJobStateMachine stateMachine = new ExecutionJobStateMachine();

    @Test
    void allowsOnlyDurableExecutionTransitions() {
        assertDoesNotThrow(() -> stateMachine.require(QUEUED, RUNNING));
        assertDoesNotThrow(() -> stateMachine.require(QUEUED, CANCELLED));
        assertDoesNotThrow(() -> stateMachine.require(RUNNING, QUEUED));
        assertDoesNotThrow(() -> stateMachine.require(RUNNING, SUCCEEDED));
        assertDoesNotThrow(() -> stateMachine.require(RUNNING, FAILED));
        assertDoesNotThrow(() -> stateMachine.require(RUNNING, INDETERMINATE));
    }

    @Test
    void rejectsTerminalAndCrossStateTransitions() {
        assertThrows(IllegalStateException.class,
                () -> stateMachine.require(SUCCEEDED, QUEUED));
        assertThrows(IllegalStateException.class,
                () -> stateMachine.require(FAILED, QUEUED));
        assertThrows(IllegalStateException.class,
                () -> stateMachine.require(CANCELLED, RUNNING));
        assertThrows(IllegalStateException.class,
                () -> stateMachine.require(INDETERMINATE, QUEUED));
        assertThrows(IllegalStateException.class,
                () -> stateMachine.require(QUEUED, SUCCEEDED));
        assertThrows(IllegalStateException.class,
                () -> stateMachine.require(RUNNING, CANCELLED));
    }
}
