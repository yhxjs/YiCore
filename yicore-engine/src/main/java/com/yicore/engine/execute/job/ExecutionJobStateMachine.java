/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import java.util.Objects;

public final class ExecutionJobStateMachine {

    public void require(ExecutionJobStatus from, ExecutionJobStatus to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        boolean allowed = switch (from) {
            case QUEUED -> to == ExecutionJobStatus.RUNNING
                    || to == ExecutionJobStatus.CANCELLED;
            case RUNNING -> to == ExecutionJobStatus.QUEUED
                    || to == ExecutionJobStatus.SUCCEEDED
                    || to == ExecutionJobStatus.FAILED
                    || to == ExecutionJobStatus.INDETERMINATE;
            case SUCCEEDED, FAILED, INDETERMINATE, CANCELLED -> false;
        };
        if (!allowed) {
            throw new IllegalStateException(
                    "illegal execution job transition: " + from + " -> " + to);
        }
    }
}
