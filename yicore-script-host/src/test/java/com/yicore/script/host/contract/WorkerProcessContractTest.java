/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.contract;

import com.yicore.script.api.launch.WorkerProcess;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shared lifecycle contract for every {@link WorkerProcess} provider. */
public abstract class WorkerProcessContractTest {

    protected abstract WorkerProcess newRunningProcess() throws Exception;

    @Test
    void streamHandlesAreStableForTheLifetimeOfTheProcess() throws Exception {
        try (WorkerProcess process = newRunningProcess()) {
            assertSame(process.stdout(), process.stdout());
            assertSame(process.stdin(), process.stdin());
            assertSame(process.stderr(), process.stderr());
        }
    }

    @Test
    void zeroTimeoutPollsWithoutWaitingForADeadProcess() throws Exception {
        try (WorkerProcess process = newRunningProcess()) {
            assertFalse(process.waitFor(Duration.ZERO));
            assertTrue(process.isAlive());
        }
    }

    @Test
    void negativeTimeoutIsRejected() throws Exception {
        try (WorkerProcess process = newRunningProcess()) {
            assertThrows(IllegalArgumentException.class,
                    () -> process.waitFor(Duration.ofNanos(-1)));
        }
    }

    @Test
    void waitForReportsInterruption() throws Exception {
        try (WorkerProcess process = newRunningProcess()) {
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread waiter = new Thread(() -> {
                Thread.currentThread().interrupt();
                try {
                    process.waitFor(Duration.ofSeconds(10));
                } catch (InterruptedException expected) {
                    interrupted.set(true);
                }
            });

            waiter.start();
            waiter.join(TimeUnit.SECONDS.toMillis(5));

            assertFalse(waiter.isAlive());
            assertTrue(interrupted.get());
        }
    }

    @Test
    void gracefulAndForcedTerminationAreIdempotent() throws Exception {
        WorkerProcess graceful = newRunningProcess();
        try {
            assertDoesNotThrow(() -> {
                graceful.destroy();
                graceful.destroy();
            });
            assertTrue(graceful.waitFor(Duration.ofSeconds(5)) || !graceful.isAlive());
        } finally {
            graceful.close();
        }

        WorkerProcess forced = newRunningProcess();
        try {
            assertDoesNotThrow(() -> {
                forced.destroyForcibly();
                forced.destroyForcibly();
            });
            assertTrue(forced.waitFor(Duration.ofSeconds(5)) || !forced.isAlive());
        } finally {
            forced.close();
        }
    }

    @Test
    void closeIsIdempotentAndLeavesATerminalProcess() throws Exception {
        WorkerProcess process = newRunningProcess();

        assertDoesNotThrow(() -> {
            process.close();
            process.close();
        });

        assertFalse(process.isAlive());
        assertTrue(process.waitFor(Duration.ZERO));
    }

    @Test
    void lifecycleMethodsAreSafeWhenCalledConcurrently() throws Exception {
        WorkerProcess process = newRunningProcess();
        try (var executor = Executors.newFixedThreadPool(4)) {
            List<java.util.concurrent.Callable<Void>> operations = List.of(
                    () -> { process.destroy(); return null; },
                    () -> { process.destroyForcibly(); return null; },
                    () -> { process.close(); return null; },
                    () -> { process.isAlive(); return null; }
            );

            for (var result : executor.invokeAll(operations)) {
                assertDoesNotThrow(() -> result.get(5, TimeUnit.SECONDS));
            }
        } finally {
            process.close();
        }

        assertFalse(process.isAlive());
    }
}
