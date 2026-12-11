/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import java.util.concurrent.atomic.AtomicReference;

/** One execution attempt; only the actual facade can confirm that business has not started. */
public final class ExecutionPhaseTracker {
    private enum Phase { UNKNOWN, NOT_STARTED, STARTED }

    private final AtomicReference<Phase> phase = new AtomicReference<>(Phase.UNKNOWN);

    public void markNotStarted() {
        phase.compareAndSet(Phase.UNKNOWN, Phase.NOT_STARTED);
    }

    public void markStarted() {
        phase.set(Phase.STARTED);
    }

    public boolean isNotStarted() {
        return phase.get() == Phase.NOT_STARTED;
    }
}
