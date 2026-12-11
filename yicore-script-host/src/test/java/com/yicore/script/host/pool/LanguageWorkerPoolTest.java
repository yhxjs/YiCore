/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.pool;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ReadyMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.transport.ScriptHostFailure;
import com.yicore.script.host.transport.WorkerClientFactory;
import com.yicore.script.host.transport.WorkerState;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;

class LanguageWorkerPoolTest {
    @Test
    void prewarmsBoundsWorkersAndRejectsAFullWaitQueue() throws Exception {
        WorkerPoolConfig config = config(1, 2, 1, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory)) {
            assertEquals(1, pool.workerCount());
            WorkerLease first = pool.acquire();
            WorkerLease second = pool.acquire();
            assertEquals(2, pool.workerCount());

            try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<?> waiting = callers.submit(() -> {
                    try (WorkerLease ignored = pool.acquire()) {
                        return null;
                    }
                });
                assertTrue(await(() -> pool.waiterCount() == 1));
                ScriptHostFailure failure = assertThrows(ScriptHostFailure.class, pool::acquire);
                assertEquals(ScriptProtocolErrorCodes.QUEUE_TIMEOUT, failure.code());

                first.close();
                waiting.get(1, TimeUnit.SECONDS);
            } finally {
                second.close();
            }
        }
    }

    @Test
    void blockedAcquirersReceiveWorkersInFifoOrder() throws Exception {
        WorkerPoolConfig config = config(1, 1, 3, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory);
             ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            WorkerLease held = pool.acquire();
            List<String> order = Collections.synchronizedList(new ArrayList<>());
            List<Future<?>> futures = new ArrayList<>();
            for (int index = 1; index <= 3; index++) {
                String name = "waiter-" + index;
                futures.add(callers.submit(() -> {
                    try (WorkerLease ignored = pool.acquire()) {
                        order.add(name);
                    }
                    return null;
                }));
                int expected = index;
                assertTrue(await(() -> pool.waiterCount() == expected));
            }

            held.close();
            for (Future<?> future : futures) {
                future.get(1, TimeUnit.SECONDS);
            }
            assertEquals(List.of("waiter-1", "waiter-2", "waiter-3"), order);
        }
    }

    @Test
    void interruptedWaiterIsRemovedAndKeepsItsInterruptFlag() throws Exception {
        WorkerPoolConfig config = config(1, 1, 2, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory)) {
            WorkerLease held = pool.acquire();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread waiter = Thread.ofPlatform().start(() -> {
                try {
                    pool.acquire();
                } catch (Throwable thrown) {
                    failure.set(thrown);
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            assertTrue(await(() -> pool.waiterCount() == 1));

            waiter.interrupt();
            waiter.join(1_000);

            assertInstanceOf(CancellationException.class, failure.get());
            assertTrue(interrupted.get());
            assertEquals(0, pool.waiterCount());
            held.close();
        }
    }

    @Test
    void queuedAcquireTimesOutAndReleasesItsWaiterSlot() {
        WorkerPoolConfig config = config(1, 1, 1, 30, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory);
             WorkerLease held = pool.acquire()) {
            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class, pool::acquire);

            assertEquals(ScriptProtocolErrorCodes.QUEUE_TIMEOUT, failure.code());
            assertEquals(0, pool.waiterCount());
        }
    }

    @Test
    void closeWakesQueuedAcquireBeforeItsQueueTimeout() throws Exception {
        WorkerPoolConfig config = config(1, 1, 1, 5_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
        LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory);
        WorkerLease held = pool.acquire();
        try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Throwable> waiting = callers.submit(() -> {
                try (WorkerLease ignored = pool.acquire()) {
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            assertTrue(await(() -> pool.waiterCount() == 1));

            pool.close();

            assertInstanceOf(IllegalStateException.class, waiting.get(1, TimeUnit.SECONDS));
            assertEquals(0, pool.waiterCount());
        } finally {
            held.close();
            pool.close();
            factory.close();
        }
    }

    @Test
    void closeCancelsAndWaitsForAWorkerStillStarting() throws Exception {
        WorkerPoolConfig config = new WorkerPoolConfig(
                1, 2, 1, 1_000, 5_000, 100, 600_000, 60_000,
                100, 1_000, 262_144, 1_048_576, 1_048_576, 2_097_152, 4_096, 300_000
        );
        BlockingStartupLauncher launcher = new BlockingStartupLauncher();
        WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
        LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory);
        WorkerLease held = pool.acquire();
        try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> starting = callers.submit(() -> {
                try (WorkerLease ignored = pool.acquire()) {
                    return null;
                }
            });
            assertTrue(launcher.awaitBlockedStartup());

            assertTrue(pool.isReady());
            held.client().close();
            assertFalse(pool.isReady(), "a pending startup must not replace healthy capacity");

            pool.close();

            assertFalse(launcher.blockedProcess().isAlive());
            ExecutionException failure = assertThrows(
                    ExecutionException.class,
                    () -> starting.get(1, TimeUnit.SECONDS)
            );
            assertInstanceOf(CancellationException.class, failure.getCause());
        } finally {
            launcher.closeBlockedProcess();
            held.close();
            pool.close();
            factory.close();
        }
    }

    @Test
    void rotatesByExecutionCountLifetimeAndIdleTimeout() throws Exception {
        MutableClock clock = new MutableClock();
        WorkerPoolConfig config = config(1, 2, 2, 1_000, 2, 100, 50);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory, clock)) {
            try (WorkerLease ignored = pool.acquire()) {
                // First execution.
            }
            try (WorkerLease ignored = pool.acquire()) {
                // Second execution rotates the worker.
            }
            assertTrue(await(() -> launcher.launchCount() == 2));

            clock.advanceMillis(101);
            try (WorkerLease ignored = pool.acquire()) {
                assertEquals(3, launcher.launchCount());
            }

            WorkerLease first = pool.acquire();
            WorkerLease second = pool.acquire();
            first.close();
            second.close();
            assertEquals(2, pool.workerCount());
            clock.advanceMillis(51);
            pool.maintainNow();
            assertEquals(1, pool.workerCount());
        }
    }

    @Test
    void discardsBadWorkersReplenishesMinIdleAndRejectsAfterClose() throws Exception {
        WorkerPoolConfig config = config(1, 1, 1, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
        LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory);
        WorkerLease lease = pool.acquire();
        launcher.lastProcess().exit();
        lease.close();

        assertTrue(await(() -> launcher.launchCount() == 2 && pool.workerCount() == 1));
        pool.close();
        assertEquals(0, pool.workerCount());
        assertThrows(IllegalStateException.class, pool::acquire);
        factory.close();
    }

    @Test
    void deadMinimumIdleWorkerIsNotReadyAndIsReplacedWithoutBorrowing() {
        WorkerPoolConfig config = config(1, 1, 1, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory)) {
            assertTrue(pool.isReady());
            launcher.lastProcess().exit();

            assertFalse(pool.isReady());
            pool.maintainNow();

            assertEquals(2, launcher.launchCount());
            assertTrue(launcher.lastProcess().isAlive());
            assertEquals(1, pool.workerCount());
            assertTrue(pool.isReady());
        }
    }

    @Test
    void failedReplacementRemainsNotReadyAndLaterMaintenanceRecovers() {
        WorkerPoolConfig config = config(1, 1, 1, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        AtomicBoolean failStart = new AtomicBoolean();
        WorkerLauncher controlled = spec -> {
            if (failStart.get()) {
                throw new IllegalStateException("worker startup unavailable");
            }
            return launcher.launch(spec);
        };
        try (WorkerClientFactory factory = new WorkerClientFactory(controlled, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory)) {
            failStart.set(true);
            launcher.lastProcess().exit();

            assertThrows(RuntimeException.class, pool::maintainNow);
            assertFalse(pool.isReady());
            assertEquals(0, pool.workerCount());
            assertThrows(RuntimeException.class, pool::maintainNow);
            assertFalse(pool.isReady());

            failStart.set(false);
            pool.maintainNow();
            assertTrue(pool.isReady());
            assertEquals(1, pool.workerCount());
        }
    }

    @Test
    void maintenanceKeepsHealthyMinimumIdleWorkersAfterIdleTimeout() {
        MutableClock clock = new MutableClock();
        WorkerPoolConfig config = config(1, 1, 1, 1_000, 100, 600_000, 50);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory, clock)) {
            clock.advanceMillis(51);
            pool.maintainNow();

            assertEquals(1, launcher.launchCount());
            assertTrue(pool.isReady());
        }
    }

    @Test
    void readinessIncludesHealthyWorkersWhileTheyAreExecuting() throws Exception {
        WorkerPoolConfig config = config(1, 1, 1, 1_000, 100, 600_000, 60_000);
        TestLauncher launcher = new TestLauncher();
        try (WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
             LanguageWorkerPool pool = new LanguageWorkerPool("groovy", config, factory);
             WorkerLease lease = pool.acquire();
             ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> pending = callers.submit(() -> lease.client().validate(
                    new ValidateMessage(ScriptProtocol.VALIDATE, ScriptProtocol.VERSION,
                            "health-check", "groovy", "health", "1", "return 1"),
                    Duration.ofSeconds(10)));
            try {
                assertTrue(await(() -> lease.client().state() == WorkerState.BUSY));
                assertTrue(pool.isReady());
                pool.maintainNow();
                assertTrue(pool.isReady());
                assertEquals(1, launcher.launchCount());
            } finally {
                lease.client().close();
            }
            assertThrows(ExecutionException.class, () -> pending.get(1, TimeUnit.SECONDS));
        }
    }

    static WorkerPoolConfig config(
            int minIdle,
            int maxWorkers,
            int queueSize,
            long queueTimeoutMs,
            int maxExecutions,
            long maxLifetimeMs,
            long idleTimeoutMs
    ) {
        return new WorkerPoolConfig(
                minIdle, maxWorkers, queueSize, queueTimeoutMs, 500, maxExecutions,
                maxLifetimeMs, idleTimeoutMs, 100, 100, 262_144, 1_048_576,
                1_048_576, 2_097_152, 4_096, 300_000
        );
    }

    static boolean await(Check condition) {
        // Awaitility 有界轮询（2s 上限）替代手工 deadline + Thread.sleep 循环；
        // 类内已有 await(Check) 助手，这里限定类名避免与方法自身递归冲突。
        // until 超时抛 ConditionTimeoutError，走到返回即条件成立。
        org.awaitility.Awaitility.await()
                .atMost(2, TimeUnit.SECONDS)
                .pollDelay(java.time.Duration.ofMillis(2))
                .until(condition::value);
        return true;
    }

    @FunctionalInterface
    interface Check {
        boolean value();
    }
}

final class TestLauncher implements WorkerLauncher {
    private final AtomicInteger launches = new AtomicInteger();
    private final AtomicReference<TestWorkerProcess> last = new AtomicReference<>();

    @Override
    public WorkerProcess launch(WorkerLaunchSpec spec) {
        try {
            TestWorkerProcess process = new TestWorkerProcess(
                    20_000L + launches.incrementAndGet(), spec);
            last.set(process);
            return process;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    int launchCount() {
        return launches.get();
    }

    TestWorkerProcess lastProcess() {
        return last.get();
    }
}

final class TestWorkerProcess implements WorkerProcess {
    private final long pid;
    private final PipedInputStream stdout = new PipedInputStream();
    private final PipedOutputStream protocolOutput;
    private final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
    private final AtomicBoolean alive = new AtomicBoolean(true);

    TestWorkerProcess(long pid, WorkerLaunchSpec spec) throws Exception {
        this.pid = pid;
        this.protocolOutput = new PipedOutputStream(stdout);
        String ready = new ProtocolCodec().writeReady(new ReadyMessage(
                ScriptProtocol.READY, ScriptProtocol.VERSION, spec.language(), spec.workerId()));
        protocolOutput.write((ready + "\n").getBytes(StandardCharsets.UTF_8));
        protocolOutput.flush();
    }

    void exit() {
        if (alive.compareAndSet(true, false)) {
            try {
                protocolOutput.close();
            } catch (IOException ignored) {
                // Test process exit closes the protocol channel.
            }
        }
    }

    @Override
    public InputStream stdout() {
        return stdout;
    }

    @Override
    public OutputStream stdin() {
        return stdin;
    }

    @Override
    public InputStream stderr() {
        return InputStream.nullInputStream();
    }

    @Override
    public long pid() {
        return pid;
    }

    @Override
    public boolean isAlive() {
        return alive.get();
    }

    @Override
    public boolean waitFor(Duration timeout) {
        return !alive.get();
    }

    @Override
    public void destroy() {
        exit();
    }

    @Override
    public void destroyForcibly() {
        exit();
    }

    @Override
    public void close() {
        exit();
    }
}

final class BlockingStartupLauncher implements WorkerLauncher {
    private final AtomicInteger launches = new AtomicInteger();
    private final CountDownLatch blockedStartup = new CountDownLatch(1);
    private final AtomicReference<BlockingReadyProcess> blocked = new AtomicReference<>();

    @Override
    public WorkerProcess launch(WorkerLaunchSpec spec) {
        try {
            int launch = launches.incrementAndGet();
            if (launch == 1) {
                return new TestWorkerProcess(30_001L, spec);
            }
            BlockingReadyProcess process = new BlockingReadyProcess(30_000L + launch);
            blocked.set(process);
            blockedStartup.countDown();
            return process;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    boolean awaitBlockedStartup() throws InterruptedException {
        return blockedStartup.await(2, TimeUnit.SECONDS);
    }

    BlockingReadyProcess blockedProcess() {
        return blocked.get();
    }

    void closeBlockedProcess() {
        BlockingReadyProcess process = blocked.get();
        if (process != null) {
            process.close();
        }
    }
}

final class BlockingReadyProcess implements WorkerProcess {
    private final long pid;
    private final PipedInputStream stdout = new PipedInputStream();
    private final PipedOutputStream protocolOutput;
    private final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
    private final AtomicBoolean alive = new AtomicBoolean(true);

    BlockingReadyProcess(long pid) throws IOException {
        this.pid = pid;
        this.protocolOutput = new PipedOutputStream(stdout);
    }

    @Override
    public InputStream stdout() {
        return stdout;
    }

    @Override
    public OutputStream stdin() {
        return stdin;
    }

    @Override
    public InputStream stderr() {
        return InputStream.nullInputStream();
    }

    @Override
    public long pid() {
        return pid;
    }

    @Override
    public boolean isAlive() {
        return alive.get();
    }

    @Override
    public boolean waitFor(Duration timeout) {
        return !alive.get();
    }

    @Override
    public void destroy() {
        close();
    }

    @Override
    public void destroyForcibly() {
        close();
    }

    @Override
    public void close() {
        alive.set(false);
        try {
            protocolOutput.close();
        } catch (IOException ignored) {
            // Test process shutdown is best effort.
        }
    }
}

final class MutableClock extends Clock {
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);

    void advanceMillis(long millis) {
        now.updateAndGet(value -> value.plusMillis(millis));
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return now.get();
    }
}
