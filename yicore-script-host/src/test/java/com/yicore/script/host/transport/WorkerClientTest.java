/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerClientTest {
    @RepeatedTest(100)
    void successfulValidationTransitionsBusyBackToIdle() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch releaseWorker = new CountDownLatch(1);
            worker.submit(() -> {
                ValidateMessage request = started.process().readValidate();
                started.process().sendValidationResult(
                        ValidationResultMessage.success(request.requestId()));
                releaseWorker.await();
                return null;
            });

            try {
                ValidationResultMessage result = started.client().validate(
                        validationRequest("request-1"), Duration.ofSeconds(1));

                assertTrue(result.success());
                assertEquals(WorkerState.IDLE, started.client().state());
                assertTrue(started.client().reusable());
            } finally {
                releaseWorker.countDown();
            }
        }
    }

    @Test
    void validationRejectsWrongResponseTypeAndMismatchedRequestId() throws Exception {
        assertValidationProtocolFailure((process, request) -> process.sendResult(
                ResultMessage.success(request.requestId(), "unexpected-execution", "wrong")));
        assertValidationProtocolFailure((process, request) -> process.sendValidationResult(
                ValidationResultMessage.success("other-request")));
    }

    @Test
    void validationTimeoutIsProtocolFailureAndReclaimsProcess() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                started.process().readValidate();
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().validate(
                            validationRequest("request-1"), Duration.ofMillis(20)));

            assertEquals(ScriptProtocolErrorCodes.PROTOCOL, failure.code());
            assertEquals("protocol", failure.stage());
            assertTrue(started.process().forcedDestroyCalls() > 0);
            assertFalse(started.process().isAlive());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.client().reusable());
        }
    }

    @Test
    void validationWorkerExitIsProtocolFailureAndReclaimsProcess() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                started.process().readValidate();
                started.process().exit();
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().validate(
                            validationRequest("request-1"), Duration.ofSeconds(1)));

            assertEquals(ScriptProtocolErrorCodes.PROTOCOL, failure.code());
            assertEquals("protocol", failure.stage());
            assertFalse(started.process().isAlive());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.client().reusable());
        }
    }

    @Test
    void successfulResultTransitionsBusyBackToIdle() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch releaseWorker = new CountDownLatch(1);
            worker.submit(() -> {
                replySuccess(started.process());
                releaseWorker.await();
                return null;
            });

            try {
                ResultMessage result = started.client().execute(
                        request("request-1", "execution-1"), Duration.ofSeconds(1));

                assertEquals("ok", result.output());
                assertEquals(WorkerState.IDLE, started.client().state());
                assertTrue(started.client().reusable());
            } finally {
                releaseWorker.countDown();
            }
        }
    }

    @Test
    void casAllowsOnlyOneInFlightRequest() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch firstReceived = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            callers.submit(() -> {
                ExecuteMessage message = started.process().readExecute();
                firstReceived.countDown();
                release.await();
                started.process().sendResult(ResultMessage.success(
                        message.requestId(), message.executionId(), "first"));
                return null;
            });
            var first = callers.submit(() -> started.client().execute(
                    request("request-1", "execution-1"), Duration.ofSeconds(1)));
            assertTrue(firstReceived.await(1, TimeUnit.SECONDS));

            assertThrows(IllegalStateException.class, () -> started.client().execute(
                    request("request-2", "execution-2"), Duration.ofSeconds(1)));
            release.countDown();
            assertEquals("first", first.get(1, TimeUnit.SECONDS).output());
        }
    }

    @Test
    void badMessagesAfterReadyAreProtocolFailuresAndKillTheWorker() throws Exception {
        assertProtocolFailure((process, request) -> process.sendStdout("not-json"));
        assertProtocolFailure((process, request) -> process.sendReady("worker-1", "groovy"));
        assertProtocolFailure((process, request) -> process.sendResult(ResultMessage.success(
                "other-request", request.executionId(), "wrong")));
        assertProtocolFailure((process, request) -> process.sendResult(ResultMessage.success(
                request.requestId(), "other-execution", "wrong")));
    }

    @Test
    void multipleResultsAndExtraStdoutAreProtocolFailures() throws Exception {
        assertProtocolFailure((process, request) -> process.sendStdoutLines(
                json(ResultMessage.success(request.requestId(), request.executionId(), "first")),
                json(ResultMessage.success(request.requestId(), request.executionId(), "second"))
        ));
        assertProtocolFailure((process, request) -> process.sendStdoutLines(
                json(ResultMessage.success(request.requestId(), request.executionId(), "first")),
                "unexpected stdout"
        ));
    }

    @Test
    void eofAfterReadyIsWorkerExit() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                started.process().readExecute();
                started.process().exit();
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().execute(request("request-1", "execution-1"),
                            Duration.ofSeconds(1)));

            assertEquals(ScriptProtocolErrorCodes.WORKER_EXIT, failure.code());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.client().reusable());
        }
    }

    @Test
    void timeoutClosesProtocolKillsAndWaitsBeforeReturning() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                started.process().readExecute();
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().execute(request("request-1", "execution-1"),
                            Duration.ofMillis(20)));

            assertEquals(ScriptProtocolErrorCodes.TIMEOUT, failure.code());
            assertFalse(started.process().isAlive());
            assertTrue(started.process().forcedDestroyCalls() > 0);
            assertEquals(WorkerState.DEAD, started.client().state());
        }
    }

    @Test
    void timeoutKillsProcessBeforeClosingProtocolStreams() throws Exception {
        FakeWorkerProcess delegate = new FakeWorkerProcess();
        delegate.sendReady("worker-1", "groovy");
        KillBeforeCloseWorkerProcess process = new KillBeforeCloseWorkerProcess(delegate);
        try (process;
             WorkerClientFactory factory = new WorkerClientFactory(
                     spec -> process, WorkerClientFactoryTest.config(200, 100));
             WorkerClient client = factory.start(WorkerClientFactoryTest.spec());
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                delegate.readExecute();
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> client.execute(request("request-1", "execution-1"),
                            Duration.ofMillis(20)));

            assertEquals(ScriptProtocolErrorCodes.TIMEOUT, failure.code());
            assertEquals(0, process.stdoutCloseWhileAlive());
            assertTrue(process.stdoutClosed());
            assertFalse(process.isAlive());
        }
    }

    @Test
    void delayedExtraResultKillsIdleWorkerBeforeItCanBeReused() throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch firstReturned = new CountDownLatch(1);
            worker.submit(() -> {
                ExecuteMessage request = started.process().readExecute();
                started.process().sendResult(ResultMessage.success(
                        request.requestId(), request.executionId(), "first"));
                firstReturned.await();
                started.process().sendResult(ResultMessage.success(
                        request.requestId(), request.executionId(), "late"));
                return null;
            });

            ResultMessage result = started.client().execute(
                    request("request-1", "execution-1"), Duration.ofSeconds(1));
            assertEquals("first", result.output());
            firstReturned.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (started.process().isAlive() && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            assertFalse(started.client().reusable());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.process().isAlive());
        }
    }

    @Test
    void killWaitOverrunLeavesADeadNonReusableClient() throws Exception {
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.refuseForcedDestroy();
        try (StartedWorker started = startWorker(process, 20);
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                process.readExecute();
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().execute(request("request-1", "execution-1"),
                            Duration.ofMillis(10)));

            assertEquals(ScriptProtocolErrorCodes.TIMEOUT, failure.code());
            assertTrue(process.isAlive());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.client().reusable());
            process.allowForcedDestroy();
        }
    }

    @Test
    void interruptKillsWaitsRestoresFlagAndThrowsCancellation() throws Exception {
        try (StartedWorker started = startWorker()) {
            CountDownLatch executeReceived = new CountDownLatch(1);
            CompletableFuture.runAsync(() -> {
                try {
                    started.process().readExecute();
                    executeReceived.countDown();
                } catch (Exception failure) {
                    throw new RuntimeException(failure);
                }
            });
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            AtomicBoolean interruptedAfterCatch = new AtomicBoolean();
            Thread caller = Thread.ofPlatform().start(() -> {
                try {
                    started.client().execute(request("request-1", "execution-1"),
                            Duration.ofSeconds(10));
                } catch (Throwable failure) {
                    thrown.set(failure);
                    interruptedAfterCatch.set(Thread.currentThread().isInterrupted());
                }
            });
            assertTrue(executeReceived.await(1, TimeUnit.SECONDS));

            caller.interrupt();
            caller.join(1_000);

            assertFalse(caller.isAlive());
            assertInstanceOf(CancellationException.class, thrown.get());
            assertTrue(interruptedAfterCatch.get());
            assertTrue(started.process().forcedDestroyCalls() > 0);
            assertFalse(started.process().isAlive());
            assertEquals(WorkerState.DEAD, started.client().state());
        }
    }

    @Test
    void resultTimeoutAndExitRaceHasExactlyOneTerminalOutcome() throws Exception {
        for (int iteration = 0; iteration < 100; iteration++) {
            FakeWorkerProcess process = new FakeWorkerProcess();
            process.sendReady("worker-1", "groovy");
            CountDownLatch scheduled = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            GateScheduler scheduler = new GateScheduler(scheduled, release);
            ExecutorService io = Executors.newFixedThreadPool(2);
            WorkerProcessReaper reaper = new WorkerProcessReaper(1);
            try (WorkerClientFactory factory = new WorkerClientFactory(
                    spec -> process,
                    WorkerClientFactoryTest.config(200, 20),
                    io,
                    scheduler,
                    reaper
            ); WorkerClient client = factory.start(WorkerClientFactoryTest.spec());
                 ExecutorService actors = Executors.newVirtualThreadPerTaskExecutor()) {
                CountDownLatch executeReceived = new CountDownLatch(1);
                AtomicReference<ExecuteMessage> received = new AtomicReference<>();
                actors.submit(() -> {
                    received.set(process.readExecute());
                    executeReceived.countDown();
                    return null;
                });
                AtomicInteger completedCalls = new AtomicInteger();
                var call = actors.submit(() -> {
                    try {
                        return client.execute(request("request-1", "execution-1"),
                                Duration.ofSeconds(30));
                    } finally {
                        completedCalls.incrementAndGet();
                    }
                });
                assertTrue(executeReceived.await(1, TimeUnit.SECONDS), "iteration " + iteration);
                assertTrue(scheduled.await(1, TimeUnit.SECONDS), "iteration " + iteration);
                var resultActor = actors.submit(() -> {
                    release.await();
                    ExecuteMessage message = received.get();
                    try {
                        process.sendResult(ResultMessage.success(
                                message.requestId(), message.executionId(), "ok"));
                    } catch (Exception ignored) {
                        // A competing exit or timeout may close the pipe first.
                    }
                    return null;
                });
                var exitActor = actors.submit(() -> {
                    release.await();
                    process.exit();
                    return null;
                });

                release.countDown();
                try {
                    ResultMessage result = call.get(1, TimeUnit.SECONDS);
                    assertEquals("ok", result.output());
                } catch (ExecutionException failure) {
                    assertInstanceOf(ScriptHostFailure.class, failure.getCause());
                }
                resultActor.get(1, TimeUnit.SECONDS);
                exitActor.get(1, TimeUnit.SECONDS);

                assertEquals(1, completedCalls.get(), "iteration " + iteration);
                assertNotEquals(WorkerState.BUSY, client.state(), "iteration " + iteration);
                assertTrue(process.forcedDestroyCalls() <= 1, "iteration " + iteration);
            }
        }
    }

    private static void assertProtocolFailure(WorkerReply reply) throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                ExecuteMessage request = started.process().readExecute();
                reply.send(started.process(), request);
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().execute(request("request-1", "execution-1"),
                            Duration.ofSeconds(1)));

            assertEquals(ScriptProtocolErrorCodes.PROTOCOL, failure.code());
            assertEquals("protocol", failure.stage());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.client().reusable());
            assertFalse(started.process().isAlive());
        }
    }

    private static void assertValidationProtocolFailure(ValidationWorkerReply reply)
            throws Exception {
        try (StartedWorker started = startWorker();
             ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> {
                ValidateMessage request = started.process().readValidate();
                reply.send(started.process(), request);
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> started.client().validate(
                            validationRequest("request-1"), Duration.ofSeconds(1)));

            assertEquals(ScriptProtocolErrorCodes.PROTOCOL, failure.code());
            assertEquals(WorkerState.DEAD, started.client().state());
            assertFalse(started.client().reusable());
            assertFalse(started.process().isAlive());
        }
    }

    private static void replySuccess(FakeWorkerProcess process) {
        try {
            ExecuteMessage request = process.readExecute();
            process.sendResult(ResultMessage.success(
                    request.requestId(), request.executionId(), "ok"));
        } catch (Exception failure) {
            throw new RuntimeException(failure);
        }
    }

    private static String json(ResultMessage result) {
        try {
            return new com.yicore.script.api.protocol.ProtocolCodec().writeResult(result);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static StartedWorker startWorker() throws Exception {
        return startWorker(new FakeWorkerProcess(), 100);
    }

    private static StartedWorker startWorker(FakeWorkerProcess process, long killWaitMs)
            throws Exception {
        process.sendReady("worker-1", "groovy");
        WorkerClientFactory factory = new WorkerClientFactory(
                spec -> process,
                WorkerClientFactoryTest.config(200, killWaitMs)
        );
        try {
            return new StartedWorker(process, factory, factory.start(WorkerClientFactoryTest.spec()));
        } catch (Exception failure) {
            factory.close();
            process.close();
            throw failure;
        }
    }

    private static ExecuteMessage request(String requestId, String executionId) {
        return new ExecuteMessage(
                ScriptProtocol.EXECUTE,
                ScriptProtocol.VERSION,
                requestId,
                executionId,
                "node-1",
                "groovy",
                "script-1",
                "v1",
                "return 'ok'",
                Map.of("value", 1),
                1_000,
                1_024
        );
    }

    private static ValidateMessage validationRequest(String requestId) {
        return new ValidateMessage(
                ScriptProtocol.VALIDATE,
                ScriptProtocol.VERSION,
                requestId,
                "groovy",
                "script-1",
                "v1",
                "throw new AssertionError('must not run')"
        );
    }

    @FunctionalInterface
    private interface WorkerReply {
        void send(FakeWorkerProcess process, ExecuteMessage request) throws Exception;
    }

    @FunctionalInterface
    private interface ValidationWorkerReply {
        void send(FakeWorkerProcess process, ValidateMessage request) throws Exception;
    }

    private record StartedWorker(
            FakeWorkerProcess process,
            WorkerClientFactory factory,
            WorkerClient client
    ) implements AutoCloseable {
        @Override
        public void close() {
            client.close();
            factory.close();
            process.close();
        }
    }

    private static final class GateScheduler extends ScheduledThreadPoolExecutor {
        private final CountDownLatch scheduled;
        private final CountDownLatch release;

        private GateScheduler(CountDownLatch scheduled, CountDownLatch release) {
            super(1);
            this.scheduled = scheduled;
            this.release = release;
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            return super.schedule(() -> {
                scheduled.countDown();
                try {
                    release.await();
                    command.run();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            }, 0, TimeUnit.MILLISECONDS);
        }
    }

    static final class KillBeforeCloseWorkerProcess implements WorkerProcess {
        private final FakeWorkerProcess delegate;
        private final AtomicInteger stdoutCloseWhileAlive = new AtomicInteger();
        private final AtomicBoolean stdoutClosed = new AtomicBoolean();
        private final AtomicBoolean forcedDestroyRequested = new AtomicBoolean();
        private final InputStream stdout;

        KillBeforeCloseWorkerProcess(FakeWorkerProcess delegate) {
            this.delegate = delegate;
            this.stdout = new InputStream() {
                @Override
                public int read() throws IOException {
                    return delegate.stdout().read();
                }

                @Override
                public int available() throws IOException {
                    return delegate.stdout().available();
                }

                @Override
                public void close() throws IOException {
                    if (delegate.isAlive()) {
                        stdoutCloseWhileAlive.incrementAndGet();
                        throw new IOException("stdout close requires a terminated process");
                    }
                    stdoutClosed.set(true);
                    delegate.stdout().close();
                }
            };
        }

        int stdoutCloseWhileAlive() {
            return stdoutCloseWhileAlive.get();
        }

        boolean stdoutClosed() {
            return stdoutClosed.get();
        }

        @Override
        public InputStream stdout() {
            return stdout;
        }

        @Override
        public OutputStream stdin() {
            return delegate.stdin();
        }

        @Override
        public InputStream stderr() {
            return delegate.stderr();
        }

        @Override
        public long pid() {
            return delegate.pid();
        }

        @Override
        public boolean isAlive() {
            return delegate.isAlive();
        }

        @Override
        public boolean waitFor(Duration timeout) throws InterruptedException {
            if (forcedDestroyRequested.get()) {
                delegate.destroyForcibly();
            }
            return delegate.waitFor(timeout);
        }

        @Override
        public void destroy() {
            delegate.destroy();
        }

        @Override
        public void destroyForcibly() {
            forcedDestroyRequested.set(true);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}
