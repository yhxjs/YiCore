/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerProcessReaperTest {

    @Test
    void interruptedTerminationStillSchedulesReapingWhenTheFollowupAliveCheckWouldFail()
            throws Exception {
        WorkerProcessReaper reaper = new WorkerProcessReaper(1, Duration.ofMillis(10),
                task -> {
                    Thread thread = new Thread(task, "test-worker-reaper-interrupted");
                    thread.setDaemon(true);
                    return thread;
                });
        FakeWorkerProcess process = stubbornProcess();
        try {
            WorkerProcessReaper.ManagedProcess managedProcess = attach(reaper, process);
            process.failAliveCheckAfter(1);
            Thread.currentThread().interrupt();

            reaper.terminate(managedProcess, Duration.ZERO);

            assertTrue(Thread.interrupted());
            assertEquals(1, reaper.reapingProcessCount());
            process.allowNextForcedDestroy();
            assertTrue(awaitManagedProcessCount(reaper, 0, Duration.ofSeconds(1)));
            assertEquals(1, process.closeCalls());
        } finally {
            Thread.interrupted();
            process.allowForcedDestroy();
            reaper.close();
            process.close();
        }
    }

    @Test
    void transientAliveCheckFailureStillSchedulesReapingAndReleasesThePermit() throws Exception {
        WorkerProcessReaper reaper = new WorkerProcessReaper(1, Duration.ofMillis(10),
                task -> {
                    Thread thread = new Thread(task, "test-worker-reaper-transient-failure");
                    thread.setDaemon(true);
                    return thread;
                });
        FakeWorkerProcess process = stubbornProcess();
        try {
            WorkerProcessReaper.ManagedProcess managedProcess = attach(reaper, process);
            process.failNextAliveCheck();

            reaper.terminate(managedProcess, Duration.ZERO);

            assertEquals(1, reaper.reapingProcessCount());
            process.allowNextForcedDestroy();
            assertTrue(awaitManagedProcessCount(reaper, 0, Duration.ofSeconds(1)));
            assertEquals(1, process.closeCalls());

            WorkerProcessReaper.Reservation released = reaper.tryReserve();
            assertNotNull(released);
            released.close();
        } finally {
            process.allowForcedDestroy();
            reaper.close();
            process.close();
        }
    }

    @Test
    void oneScannerReapsMultipleProcessesAndReleasesEachPermitOnce() throws Exception {
        AtomicInteger scannerThreads = new AtomicInteger();
        AtomicReference<Thread> scannerThread = new AtomicReference<>();
        ThreadFactory threadFactory = task -> {
            scannerThreads.incrementAndGet();
            Thread thread = new Thread(task, "test-worker-reaper");
            thread.setDaemon(true);
            scannerThread.set(thread);
            return thread;
        };
        WorkerProcessReaper reaper = new WorkerProcessReaper(
                2, Duration.ofMillis(10), threadFactory);
        FakeWorkerProcess first = stubbornProcess();
        FakeWorkerProcess second = stubbornProcess();
        try {
            WorkerProcessReaper.ManagedProcess firstManaged = attach(reaper, first);
            WorkerProcessReaper.ManagedProcess secondManaged = attach(reaper, second);
            assertNull(reaper.tryReserve());

            reaper.terminate(firstManaged, Duration.ZERO);
            reaper.terminate(secondManaged, Duration.ZERO);
            assertEquals(2, reaper.managedProcessCount());
            assertEquals(2, reaper.reapingProcessCount());
            assertTrue(awaitForcedDestroyCalls(first, 2, Duration.ofSeconds(1)));
            assertTrue(awaitForcedDestroyCalls(second, 2, Duration.ofSeconds(1)));
            assertEquals(1, scannerThreads.get());

            first.allowNextForcedDestroy();
            assertTrue(awaitManagedProcessCount(reaper, 1, Duration.ofSeconds(1)));
            assertEquals(1, first.closeCalls());

            second.allowNextForcedDestroy();
            assertTrue(awaitManagedProcessCount(reaper, 0, Duration.ofSeconds(1)));
            assertEquals(1, second.closeCalls());

            WorkerProcessReaper.Reservation firstReleased = reaper.tryReserve();
            WorkerProcessReaper.Reservation secondReleased = reaper.tryReserve();
            assertNotNull(firstReleased);
            assertNotNull(secondReleased);
            firstReleased.close();
            secondReleased.close();

            reaper.close();
            assertTrue(awaitThreadExit(scannerThread.get(), Duration.ofSeconds(1)));
        } finally {
            first.allowForcedDestroy();
            second.allowForcedDestroy();
            reaper.close();
            first.close();
            second.close();
        }
    }

    private static FakeWorkerProcess stubbornProcess() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.refuseForcedDestroy();
        return process;
    }

    private static WorkerProcessReaper.ManagedProcess attach(
            WorkerProcessReaper reaper,
            FakeWorkerProcess process
    ) {
        WorkerProcessReaper.Reservation reservation = reaper.tryReserve();
        assertNotNull(reservation);
        return reservation.attach(process);
    }

    private static boolean awaitForcedDestroyCalls(
            FakeWorkerProcess process,
            int expected,
            Duration timeout
    ) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (process.forcedDestroyCalls() < expected && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return process.forcedDestroyCalls() >= expected;
    }

    private static boolean awaitManagedProcessCount(
            WorkerProcessReaper reaper,
            int expected,
            Duration timeout
    ) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (reaper.managedProcessCount() != expected && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return reaper.managedProcessCount() == expected;
    }

    private static boolean awaitThreadExit(Thread thread, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (thread.isAlive() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return !thread.isAlive();
    }
}
