/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;

import com.yicore.script.host.transport.WorkerClient;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WorkerLease implements AutoCloseable {
    private final WorkerClient client;
    private final Runnable release;
    private final AtomicBoolean closed = new AtomicBoolean();

    WorkerLease(WorkerClient client, Runnable release) {
        this.client = Objects.requireNonNull(client, "client");
        this.release = Objects.requireNonNull(release, "release");
    }

    public WorkerClient client() {
        return client;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            release.run();
        }
    }
}
