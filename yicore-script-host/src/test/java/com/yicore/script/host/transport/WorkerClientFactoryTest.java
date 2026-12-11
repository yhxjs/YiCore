/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.host.config.WorkerPoolConfig;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;

class WorkerClientFactoryTest {
    @Test
    void executeAndValidateTimeoutsCompleteWhileRetiredProcessesOccupyAllReaders() throws Exception {
        List<FakeWorkerProcess> processes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            FakeWorkerProcess process = new FakeWorkerProcess();
            process.sendReady("worker-" + i, "groovy");
            processes.add(process);
        }
        AtomicInteger next = new AtomicInteger();
        ThreadPoolExecutor readers = WorkerClientFactory.boundedIoExecutor(4);
        try (WorkerClientFactory factory = new WorkerClientFactory(
                spec -> processes.get(next.getAndIncrement()), config(1_000, 20), readers,
                Executors.newSingleThreadScheduledExecutor(), new WorkerProcessReaper(4));
             ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            WorkerClient retiredFirst = factory.start(spec());
            WorkerClient retiredSecond = factory.start(spec());
            await().atMost(Duration.ofSeconds(2)).until(() -> readers.getActiveCount() == 4);
            processes.get(0).refuseForcedDestroy();
            processes.get(1).refuseForcedDestroy();
            retiredFirst.close();
            retiredSecond.close();
            WorkerClient executing = factory.start(spec());
            WorkerClient validating = factory.start(spec());
            await().atMost(Duration.ofSeconds(2)).until(() ->
                    readers.getActiveCount() == 8 && readers.getQueue().isEmpty());

            var execution = callers.submit(() -> assertThrows(ScriptHostFailure.class,
                    () -> executing.execute(new ExecuteMessage(
                            ScriptProtocol.EXECUTE, ScriptProtocol.VERSION, "request-execute",
                            "execution-1", "node-1", "groovy", "script-1", "v1", "return 1",
                            Map.of(), 100, 1_024), Duration.ofMillis(100))));
            var validation = callers.submit(() -> assertThrows(ScriptHostFailure.class,
                    () -> validating.validate(new ValidateMessage(
                            ScriptProtocol.VALIDATE, ScriptProtocol.VERSION, "request-validate",
                            "groovy", "script-1", "v1", "return 1"), Duration.ofMillis(100))));
            try {
                assertEquals(ScriptProtocolErrorCodes.TIMEOUT, execution.get(1, TimeUnit.SECONDS).code());
                assertEquals(ScriptProtocolErrorCodes.PROTOCOL, validation.get(1, TimeUnit.SECONDS).code());
                assertTrue(processes.get(2).forcedDestroyCalls() > 0);
                assertTrue(processes.get(3).forcedDestroyCalls() > 0);
                assertTrue(processes.get(0).isAlive());
                assertTrue(processes.get(1).isAlive());
                assertFalse(executing.reusable());
                assertFalse(validating.reusable());
            } finally {
                processes.get(0).allowForcedDestroy();
                processes.get(1).allowForcedDestroy();
                execution.cancel(true);
                validation.cancel(true);
                executing.close();
                validating.close();
            }
        } finally {
            for (FakeWorkerProcess process : processes) {
                process.close();
            }
        }
    }

    @Test
    void closeDoesNotWaitForBlockedLaunchAndTheStartCannotPublishAClient() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendReady("worker-1", "groovy");
        CountDownLatch launcherEntered = new CountDownLatch(1);
        CountDownLatch allowLaunch = new CountDownLatch(1);
        CountDownLatch closeAttempted = new CountDownLatch(1);
        CountDownLatch closeReturned = new CountDownLatch(1);
        WorkerClientFactory factory = new WorkerClientFactory(
                spec -> {
                    launcherEntered.countDown();
                    try {
                        if (!allowLaunch.await(2, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("launch was not released");
                        }
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("launch interrupted", failure);
                    }
                    return process;
                },
                config(1_000, 20),
                1
        );
        CompletableFuture<WorkerClient> start = CompletableFuture.supplyAsync(
                () -> factory.start(spec()));
        Thread closer = new Thread(() -> {
            closeAttempted.countDown();
            factory.close();
            closeReturned.countDown();
        }, "test-worker-factory-close");
        try {
            assertTrue(launcherEntered.await(1, TimeUnit.SECONDS));
            closer.start();
            assertTrue(closeAttempted.await(1, TimeUnit.SECONDS));

            assertTrue(closeReturned.await(1, TimeUnit.SECONDS));
            allowLaunch.countDown();
            java.util.concurrent.ExecutionException failure = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> start.get(2, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof ScriptHostFailure);
            assertEquals(ScriptProtocolErrorCodes.WORKER_START,
                    ((ScriptHostFailure) failure.getCause()).code());
        } finally {
            allowLaunch.countDown();
            start.handle((client, failure) -> {
                if (client != null) {
                    client.close();
                }
                return null;
            }).get(2, TimeUnit.SECONDS);
            closer.join(2_000);
            factory.close();
            process.close();
        }
        assertFalse(closer.isAlive());
        assertEquals(0, closeReturned.getCount());
        assertTrue(start.isCompletedExceptionally());
    }

    @Test
    void defaultManagedCapacityIsFourTimesThePerLanguageWorkerLimit() {
        try (WorkerClientFactory factory = new WorkerClientFactory(
                spec -> { throw new AssertionError("launcher must not be called"); },
                WorkerPoolConfig.defaults())) {
            assertEquals(16, factory.managedProcessCapacity());
        }
    }

    @Test
    void ioExecutorHasAThreadAndQueueBoundDerivedFromManagedCapacity() {
        ThreadPoolExecutor executor = WorkerClientFactory.boundedIoExecutor(3);
        try {
            assertEquals(6, executor.getCorePoolSize());
            assertEquals(6, executor.getMaximumPoolSize());
            assertEquals(6, executor.getQueue().remainingCapacity());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void terminationExecutorHasAThreadAndQueueBoundDerivedFromManagedCapacity() {
        ThreadPoolExecutor executor = WorkerClientFactory.boundedTerminationExecutor(3);
        try {
            assertEquals(3, executor.getCorePoolSize());
            assertEquals(3, executor.getMaximumPoolSize());
            assertEquals(3, executor.getQueue().remainingCapacity());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void closedFactoryRejectsBeforeCallingTheLauncher() {
        AtomicInteger launcherCalls = new AtomicInteger();
        WorkerClientFactory factory = new WorkerClientFactory(
                spec -> {
                    launcherCalls.incrementAndGet();
                    throw new AssertionError("launcher must not be called");
                },
                config(200, 20),
                1
        );
        factory.close();

        ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                () -> factory.start(spec()));

        assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code());
        assertEquals(0, launcherCalls.get());
    }

    @Test
    void failedLaunchReleasesItsReservation() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendReady("worker-1", "groovy");
        AtomicInteger launcherCalls = new AtomicInteger();

        try (process;
             WorkerClientFactory factory = new WorkerClientFactory(
                     spec -> {
                         if (launcherCalls.getAndIncrement() == 0) {
                             throw new IllegalStateException("launch failed");
                         }
                         return process;
                     },
                     config(200, 20),
                     1)) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> factory.start(spec()));
            assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code());
            assertEquals(0, factory.managedProcessCount());

            try (WorkerClient client = factory.start(spec())) {
                assertTrue(client.reusable());
                assertEquals(2, launcherCalls.get());
            }
        }
    }

    @Test
    void managedCapacityRejectsBeforeLaunchUntilAStubbornProcessIsReaped() throws Exception {
        FakeWorkerProcess first = new FakeWorkerProcess();
        first.sendReady("worker-1", "groovy");
        first.refuseForcedDestroy();
        FakeWorkerProcess second = new FakeWorkerProcess();
        second.sendReady("worker-2", "groovy");
        AtomicInteger launcherCalls = new AtomicInteger();

        try (first; second;
             WorkerClientFactory factory = new WorkerClientFactory(
                     spec -> launcherCalls.getAndIncrement() == 0 ? first : second,
                     config(200, 20),
                     1)) {
            WorkerClient firstClient = factory.start(spec());
            firstClient.close();
            assertTrue(first.isAlive());

            for (int attempt = 0; attempt < 20; attempt++) {
                ScriptHostFailure saturated = assertThrows(ScriptHostFailure.class,
                        () -> factory.start(spec()));
                assertEquals(ScriptProtocolErrorCodes.WORKER_START, saturated.code());
            }
            assertEquals(1, launcherCalls.get());
            assertEquals(1, factory.managedProcessCount());

            first.allowNextForcedDestroy();
            assertTrue(awaitManagedProcessCount(factory, 0, Duration.ofSeconds(2)));

            try (WorkerClient secondClient = factory.start(spec())) {
                assertEquals(2, launcherCalls.get());
                assertTrue(secondClient.reusable());
            }
        } finally {
            first.allowForcedDestroy();
        }
    }

    @Test
    void acceptsOneMatchingReadyAndTransitionsToIdle() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendReady("worker-1", "groovy");

        try (WorkerClientFactory factory = factory(process, 200, 100);
             WorkerClient client = factory.start(spec())) {
            assertEquals(WorkerState.IDLE, client.state());
            assertEquals(process.pid(), client.pid());
            assertTrue(client.reusable());
        }
    }

    @Test
    void startupTimeoutIsWorkerStartAndKillsTheProcess() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();

        try (WorkerClientFactory factory = factory(process, 20, 100)) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> factory.start(spec()));

            assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code());
            assertEquals("startup", failure.stage());
            assertFalse(failure.workerReusable());
            assertTrue(process.forcedDestroyCalls() > 0);
            assertFalse(process.isAlive());
        }
    }

    @Test
    void startupTimeoutKillsProcessBeforeClosingProtocolStreams() throws Exception {
        FakeWorkerProcess delegate = new FakeWorkerProcess();
        WorkerClientTest.KillBeforeCloseWorkerProcess process =
                new WorkerClientTest.KillBeforeCloseWorkerProcess(delegate);

        try (process;
             WorkerClientFactory factory = new WorkerClientFactory(
                     spec -> process, config(20, 100))) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> factory.start(spec()));

            assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code());
            assertEquals(0, process.stdoutCloseWhileAlive());
            assertTrue(process.stdoutClosed());
            assertFalse(process.isAlive());
        }
    }

    @Test
    void closeDoesNotAbandonDelayedProcessReaping() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.refuseForcedDestroy();
        WorkerClientFactory factory = factory(process, 20, 20);
        try (process) {
            assertThrows(ScriptHostFailure.class, () -> factory.start(spec()));
            assertTrue(awaitForcedDestroyCalls(process, 2, Duration.ofSeconds(1)));
            assertTrue(process.isAlive());

            factory.close();
            process.allowNextForcedDestroy();

            assertTrue(awaitProcessExit(process, Duration.ofSeconds(2)));
            assertTrue(awaitManagedProcessCount(factory, 0, Duration.ofSeconds(1)));
            assertEquals(1, process.closeCalls());
        } finally {
            factory.close();
        }
    }

    @Test
    void exitBeforeReadyIsWorkerStart() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.exit();

        try (WorkerClientFactory factory = factory(process, 100, 100)) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> factory.start(spec()));

            assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code());
            assertEquals(WorkerState.DEAD, failure.workerState());
        }
    }

    @Test
    void malformedVersionAndLanguageAreWorkerStartFailures() throws Exception {
        assertHandshakeFailure("not-json");
        assertHandshakeFailure(
                "{\"type\":\"READY\",\"protocolVersion\":3,\"language\":\"groovy\",\"workerId\":\"worker-1\"}");
        assertHandshakeFailure(
                "{\"type\":\"READY\",\"protocolVersion\":2,\"language\":\"js\",\"workerId\":\"worker-1\"}");
    }

    @Test
    void acceptsOpaqueWorkerIdAssignedByWorker() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendReady("worker-assigned", "groovy");

        try (WorkerClientFactory factory = factory(process, 100, 100);
             WorkerClient client = factory.start(spec())) {
            assertEquals(WorkerState.IDLE, client.state());
        }
    }

    @Test
    void secondReadyDuringStartupIsAWorkerStartFailure() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendReady("worker-1", "groovy");
        process.sendReady("worker-1", "groovy");

        try (WorkerClientFactory factory = factory(process, 100, 100)) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> factory.start(spec()));

            assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code());
            assertEquals(WorkerState.DEAD, failure.workerState());
            assertFalse(process.isAlive());
        }
    }

    @Test
    void startsStderrDrainingBeforeWaitingForReady() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        byte[] flood = "x".repeat(128 * 1024).getBytes(StandardCharsets.UTF_8);
        CompletableFuture<Void> worker = CompletableFuture.runAsync(() -> {
            try {
                process.sendStderr(flood);
                process.sendReady("worker-1", "groovy");
            } catch (Exception failure) {
                throw new RuntimeException(failure);
            }
        });

        try (WorkerClientFactory factory = factory(process, 2_000, 100);
             WorkerClient client = factory.start(spec())) {
            worker.get(2, TimeUnit.SECONDS);
            assertEquals(WorkerState.IDLE, client.state());
        }
    }

    private static void assertHandshakeFailure(String line) throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendStdout(line);
        try (WorkerClientFactory factory = factory(process, 100, 100)) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> factory.start(spec()));

            assertEquals(ScriptProtocolErrorCodes.WORKER_START, failure.code(), line);
            assertEquals(WorkerState.DEAD, failure.workerState(), line);
            assertFalse(process.isAlive(), line);
        }
    }

    private static WorkerClientFactory factory(
            FakeWorkerProcess process,
            long startupTimeoutMs,
            long killWaitMs
    ) {
        return new WorkerClientFactory(spec -> process, config(startupTimeoutMs, killWaitMs));
    }

    static WorkerPoolConfig config(long startupTimeoutMs, long killWaitMs) {
        return new WorkerPoolConfig(
                1, 1, 1, 100, startupTimeoutMs, 100, 600_000, 60_000,
                killWaitMs, 100, 262_144, 1_048_576, 1_048_576, 2_097_152, 4_096, 300_000
        );
    }

    static WorkerLaunchSpec spec() {
        return new WorkerLaunchSpec("worker-1", "groovy");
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

    private static boolean awaitProcessExit(FakeWorkerProcess process, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (process.isAlive() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return !process.isAlive();
    }

    private static boolean awaitManagedProcessCount(
            WorkerClientFactory factory,
            int expected,
            Duration timeout
    ) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (factory.managedProcessCount() != expected && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return factory.managedProcessCount() == expected;
    }
}
