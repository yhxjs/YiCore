/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.gateway;

import java.net.SocketTimeoutException;
import java.util.concurrent.*;

/** Bounds the JDK HTTP exchange's blocking network phases without timing out business actions. */
final class GatewayRequestExecutor implements Executor, AutoCloseable {
    private static final long IO_TIMEOUT_MILLIS = 5000;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), r -> new Thread(r, "yicore-gateway-rpc"));
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
            r -> new Thread(r, "yicore-gateway-rpc-deadline"));
    private final ThreadLocal<Deadline> active = new ThreadLocal<>();

    GatewayRequestExecutor() {
        workers.allowCoreThreadTimeOut(true);
        deadlines.setRemoveOnCancelPolicy(true);
    }

    @Override public void execute(Runnable exchange) {
        workers.execute(() -> {
            beginPhase(); // Header parsing happens inside the JDK task, before the HTTP handler.
            try { exchange.run(); }
            finally { endPhase(); }
        });
    }

    void requestReadComplete() throws SocketTimeoutException {
        if (endPhase()) throw new SocketTimeoutException("Gateway request read timed out");
    }

    void beginResponse() { endPhase(); beginPhase(); }

    private void beginPhase() {
        var deadline = new Deadline(Thread.currentThread());
        active.set(deadline);
        deadline.task = deadlines.schedule(deadline::expire, IO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
    }

    private boolean endPhase() {
        Deadline deadline = active.get();
        if (deadline == null) return false;
        active.remove();
        return deadline.cancel();
    }

    private static final class Deadline {
        private final Thread owner;
        private boolean active = true, expired;
        private ScheduledFuture<?> task;
        Deadline(Thread owner) { this.owner = owner; }
        synchronized void expire() {
            if (!active) return;
            expired = true;
            // JDK HttpServer uses interruptible SocketChannels: this closes a blocked read/write.
            owner.interrupt();
        }
        synchronized boolean cancel() {
            active = false;
            task.cancel(false);
            // The same lock prevents a late timer from interrupting the next exchange on this worker.
            if (expired) Thread.interrupted();
            return expired;
        }
    }

    @Override public void close() { workers.shutdownNow(); deadlines.shutdownNow(); }
}
