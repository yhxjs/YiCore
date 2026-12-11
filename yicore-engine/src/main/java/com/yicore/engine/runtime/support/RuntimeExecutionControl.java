/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.support;

import com.yicore.runtime.budget.CancellationToken;
import com.yicore.runtime.budget.Deadline;

import java.util.Objects;

public final class RuntimeExecutionControl implements ExecutionControl {
    private final String nodeId;
    private final CancellationToken cancellation;
    private final Deadline deadline;

    public RuntimeExecutionControl(String nodeId, CancellationToken cancellation, Deadline deadline) {
        if (nodeId == null || nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId must not be blank");
        }
        this.nodeId = nodeId;
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
    }

    @Override
    public void checkpoint() {
        cancellation.throwIfCancelled(nodeId);
        deadline.throwIfExpired(nodeId);
    }

    @Override
    public long remainingMillis() {
        return deadline.remaining().toMillis();
    }
}
