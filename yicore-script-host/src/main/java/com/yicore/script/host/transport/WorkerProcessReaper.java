/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerProcess;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

final class WorkerProcessReaper implements AutoCloseable {
    private static final Duration DEFAULT_SCAN_INTERVAL = Duration.ofSeconds(1);

    private final int capacity;
    private final Semaphore permits;
    private final Set<ManagedProcess> managedProcesses = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService scanner;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean scannerStopped = new AtomicBoolean();

    WorkerProcessReaper(int capacity) {
        this(capacity, DEFAULT_SCAN_INTERVAL, daemonThreads("script-worker-reaper-"));
    }

    WorkerProcessReaper(int capacity, Duration scanInterval, ThreadFactory threadFactory) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be greater than zero");
        }
        Objects.requireNonNull(scanInterval, "scanInterval");
        if (scanInterval.isZero() || scanInterval.isNegative()) {
            throw new IllegalArgumentException("scanInterval must be greater than zero");
        }
        this.capacity = capacity;
        this.permits = new Semaphore(capacity, true);
        this.scanner = Executors.newSingleThreadScheduledExecutor(
                Objects.requireNonNull(threadFactory, "threadFactory"));
        scanner.scheduleWithFixedDelay(
                this::scan,
                scanInterval.toNanos(),
                scanInterval.toNanos(),
                TimeUnit.NANOSECONDS
        );
    }

    Reservation tryReserve() {
        if (closed.get() || !permits.tryAcquire()) {
            return null;
        }
        if (closed.get()) {
            permits.release();
            stopScannerIfDrained();
            return null;
        }
        return new Reservation(this);
    }

    void terminate(ManagedProcess managedProcess, Duration wait) {
        Objects.requireNonNull(managedProcess, "managedProcess");
        Objects.requireNonNull(wait, "wait");
        if (wait.isNegative()) {
            throw new IllegalArgumentException("wait must not be negative");
        }
        if (managedProcess.owner != this || managedProcess.completed.get()) {
            return;
        }

        boolean interrupted = false;
        try {
            try {
                if (managedProcess.completeIfDead()) {
                    return;
                }
                managedProcess.process.destroyForcibly();
                boolean dead = managedProcess.process.waitFor(wait)
                        || !managedProcess.process.isAlive();
                if (dead) {
                    managedProcess.completeIfDead();
                } else {
                    managedProcess.requestReap();
                }
            } catch (InterruptedException failure) {
                interrupted = true;
                managedProcess.requestReap();
            } catch (RuntimeException failure) {
                managedProcess.requestReap();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    int capacity() {
        return capacity;
    }

    int managedProcessCount() {
        return managedProcesses.size();
    }

    int reapingProcessCount() {
        int count = 0;
        for (ManagedProcess managedProcess : managedProcesses) {
            if (managedProcess.reaping.get()) {
                count++;
            }
        }
        return count;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            managedProcesses.forEach(ManagedProcess::requestReap);
            scan();
        }
        stopScannerIfDrained();
    }

    private void register(ManagedProcess managedProcess) {
        managedProcesses.add(managedProcess);
        if (closed.get()) {
            managedProcess.requestReap();
        }
    }

    private void releaseReservation() {
        permits.release();
        stopScannerIfDrained();
    }

    private void completed(ManagedProcess managedProcess) {
        managedProcess.closeResources();
        permits.release();
        managedProcesses.remove(managedProcess);
        stopScannerIfDrained();
    }

    private void scan() {
        for (ManagedProcess managedProcess : managedProcesses) {
            if (!managedProcess.reaping.get() || managedProcess.completed.get()) {
                continue;
            }
            try {
                if (managedProcess.completeIfDead()) {
                    continue;
                }
                managedProcess.process.destroyForcibly();
                if (managedProcess.process.waitFor(Duration.ZERO)
                        || !managedProcess.process.isAlive()) {
                    managedProcess.completeIfDead();
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException ignored) {
                // A later bounded scan retries provider cleanup.
            }
        }
    }

    private void stopScannerIfDrained() {
        if (closed.get()
                && managedProcesses.isEmpty()
                && permits.availablePermits() == capacity
                && scannerStopped.compareAndSet(false, true)) {
            scanner.shutdown();
        }
    }

    static final class Reservation implements AutoCloseable {
        private final WorkerProcessReaper owner;
        private final AtomicBoolean open = new AtomicBoolean(true);

        private Reservation(WorkerProcessReaper owner) {
            this.owner = owner;
        }

        ManagedProcess attach(WorkerProcess process) {
            Objects.requireNonNull(process, "process");
            if (!open.compareAndSet(true, false)) {
                throw new IllegalStateException("reservation is no longer open");
            }
            ManagedProcess managedProcess = new ManagedProcess(owner, process);
            owner.register(managedProcess);
            return managedProcess;
        }

        @Override
        public void close() {
            if (open.compareAndSet(true, false)) {
                owner.releaseReservation();
            }
        }
    }

    static final class ManagedProcess {
        private final WorkerProcessReaper owner;
        private final WorkerProcess process;
        private final AtomicReference<StderrDrainer> stderrDrainer = new AtomicReference<>();
        private final AtomicBoolean reaping = new AtomicBoolean();
        private final AtomicBoolean completed = new AtomicBoolean();

        private ManagedProcess(WorkerProcessReaper owner, WorkerProcess process) {
            this.owner = owner;
            this.process = process;
        }

        WorkerProcess process() {
            return process;
        }

        void stderrDrainer(StderrDrainer value) {
            Objects.requireNonNull(value, "value");
            if (!stderrDrainer.compareAndSet(null, value)) {
                throw new IllegalStateException("stderr drainer is already attached");
            }
            if (completed.get() && stderrDrainer.compareAndSet(value, null)) {
                value.close();
            }
        }

        private void requestReap() {
            reaping.set(true);
        }

        private boolean completeIfDead() {
            if (completed.get()) {
                return true;
            }
            if (process.isAlive()) {
                return false;
            }
            if (completed.compareAndSet(false, true)) {
                owner.completed(this);
            }
            return true;
        }

        private void closeResources() {
            closeQuietly(process.stdout());
            closeQuietly(process.stdin());
            StderrDrainer drainer = stderrDrainer.getAndSet(null);
            if (drainer != null) {
                drainer.close();
            } else {
                closeQuietly(process.stderr());
            }
            closeQuietly(process);
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Cleanup completion and permit release are authoritative.
        }
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, prefix + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
