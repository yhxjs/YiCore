/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Schedules replenishment, reports maintenance failures, and bounds shutdown waits. */
final class WorkerPoolMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerPoolMaintenance.class);
    private static final long MAINTENANCE_WARN_INTERVAL_MS = 60_000L;
    private final AtomicLong lastMaintenanceWarnMs = new AtomicLong();
    private final ScheduledExecutorService maintenance;
    private final String language;
    private final Clock clock;
    private final Runnable maintain;

    WorkerPoolMaintenance(String language, Clock clock, Runnable maintain) {
        this.language = language;
        this.clock = clock;
        this.maintain = maintain;
        this.maintenance = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "script-pool-" + language + "-maintenance");
            thread.setDaemon(true);
            return thread;
        });
    }

    void start(long idleTimeoutMs) {
        long interval = Math.max(1, Math.min(1_000, idleTimeoutMs));
        maintenance.scheduleWithFixedDelay(this::maintainSafely, interval, interval, TimeUnit.MILLISECONDS);
    }

    void execute(Runnable task) { maintenance.execute(task); }
    void shutdownNow() { maintenance.shutdownNow(); }

    void maintainNow() {
        try {
            maintenance.submit(maintain).get();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Worker pool maintenance interrupted");
        } catch (ExecutionException failure) {
            throw propagate(failure.getCause());
        }
    }

    private void maintainSafely() {
        try {
            maintain.run();
            lastMaintenanceWarnMs.set(0);
        } catch (RuntimeException failure) {
            // A later maintenance pass retries cleanup and replenishment.
            // 静默吞掉会让 worker 启动失败（jar 缺失、tmp 不可写等）完全不可诊断，
            // 这里限频输出警告并保留原始异常栈。
            long nowMs = clock.millis();
            long last = lastMaintenanceWarnMs.get();
            if (last == 0 || nowMs - last >= MAINTENANCE_WARN_INTERVAL_MS) {
                if (lastMaintenanceWarnMs.compareAndSet(last, nowMs)) {
                    LOG.warn("worker pool maintenance failed language={}: {}",
                            language, failure.getMessage(), failure);
                }
            }
        }
    }

    void awaitShutdown(CountDownLatch[] pendingCreations, long graceMs) {
        boolean interrupted = false;
        long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(graceMs);
        try {
            for (CountDownLatch creation : pendingCreations) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    creation.await(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException failure) {
                    interrupted = true;
                }
            }
            long remaining = deadline - System.nanoTime();
            if (remaining > 0) {
                try {
                    maintenance.awaitTermination(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException failure) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private RuntimeException propagate(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            return runtime;
        }
        return new IllegalStateException("Worker pool maintenance failed", failure);
    }

}
