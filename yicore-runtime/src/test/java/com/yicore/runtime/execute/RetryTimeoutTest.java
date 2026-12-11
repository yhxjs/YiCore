/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static com.yicore.runtime.execute.ResilienceTestSupport.action;
import static com.yicore.runtime.execute.ResilienceTestSupport.compile;
import static com.yicore.runtime.execute.ResilienceTestSupport.componentNode;
import static com.yicore.runtime.execute.ResilienceTestSupport.limitsWithTimeout;
import static com.yicore.runtime.execute.ResilienceTestSupport.options;
import static com.yicore.runtime.execute.ResilienceTestSupport.registry;
import static com.yicore.runtime.execute.ResilienceTestSupport.runtime;
import static com.yicore.runtime.execute.ResilienceTestSupport.tryNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryTimeoutTest {

    @Test
    void retryableFailureSucceedsOnThirdAttemptAndEmitsAttemptTrace() {
        AtomicInteger calls = new AtomicInteger();
        List<Integer> attempts = new ArrayList<>();
        MutableComponentRegistry components = registry(action("flaky", request -> {
            attempts.add(request.attempt());
            if (calls.incrementAndGet() < 3) {
                throw retryableFailure(request.nodeId(), "flaky");
            }
            request.vars().set("output.done", true);
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, componentNode("flaky-node", "flaky", new ResiliencePolicy(0, 2, 0))),
                Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(3, calls.get());
        assertEquals(List.of(1, 2, 3), attempts);
        assertEquals(Map.of("done", true), result.output());
        assertEquals(3, count(result, TraceEventType.ATTEMPT_STARTED));
        assertEquals(3, count(result, TraceEventType.ATTEMPT_FINISHED));
    }

    @Test
    void nonRetryableFailureRunsOnlyOnce() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("fail", request -> {
            calls.incrementAndGet();
            throw new IllegalStateException("private");
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, componentNode("fail-node", "fail", new ResiliencePolicy(0, 5, 0))),
                Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(1, calls.get());
        assertEquals(1, count(result, TraceEventType.ATTEMPT_STARTED));
        assertFalse(result.error().retryable());
    }

    @Test
    void catchRunsOnlyAfterTheFinalRetryableFailure() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger callsSeenByCatch = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("always-fail", request -> {
                    calls.incrementAndGet();
                    throw retryableFailure(request.nodeId(), "always-fail");
                }),
                action("catch", request -> {
                    callsSeenByCatch.set(calls.get());
                    assertEquals(ErrorCodes.COMPONENT_FAILED, request.input().get("failure.code"));
                    assertEquals(true, request.input().get("failure.retryable"));
                    request.vars().set("output.caught", true);
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, tryNode(
                        "try",
                        componentNode("flaky-node", "always-fail", new ResiliencePolicy(0, 2, 0)),
                        componentNode("catch-node", "catch"),
                        List.of("YC-COMPONENT-*"),
                        "failure",
                        null)),
                Map.of(), options());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(3, calls.get());
        assertEquals(3, callsSeenByCatch.get());
        assertEquals(Map.of("caught", true), result.output());
    }

    @Test
    void cancellationAndDeadlineStopBeforeRetryBackoff() {
        CancellationSource cancellation = new CancellationSource();
        MutableClock clock = new MutableClock(ResilienceTestSupport.NOW);
        AtomicInteger cancelCalls = new AtomicInteger();
        AtomicInteger deadlineCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                action("cancel", request -> {
                    cancelCalls.incrementAndGet();
                    cancellation.cancel("stop retries");
                    throw retryableFailure(request.nodeId(), "cancel");
                }),
                action("deadline", request -> {
                    deadlineCalls.incrementAndGet();
                    clock.advance(Duration.ofMillis(101));
                    throw retryableFailure(request.nodeId(), "deadline");
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult cancelled = runtime.execute(
                compile(components, componentNode("cancel-node", "cancel", new ResiliencePolicy(0, 3, 1_000))),
                Map.of(), options(Clock.fixed(ResilienceTestSupport.NOW, ZoneId.of("UTC")),
                        cancellation, event -> { }));
        ExecutionResult timedOut = runtime.execute(
                compile(components, componentNode("deadline-node", "deadline",
                                new ResiliencePolicy(0, 3, 1_000)),
                        limitsWithTimeout(100)),
                Map.of(), options(clock, new CancellationSource(), event -> { }));

        assertEquals(ExecutionStatus.CANCELLED, cancelled.status());
        assertEquals(1, cancelCalls.get());
        assertEquals(ExecutionStatus.TIMED_OUT, timedOut.status());
        assertEquals(1, deadlineCalls.get());
    }

    @Test
    void nodeTimeoutInterruptsAttemptAndNeverCommitsLateContext() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean cancellationObserved = new AtomicBoolean();
        MutableComponentRegistry components = registry(action("slow", request -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                interrupted.set(true);
                cancellationObserved.set(request.cancellation().isCancelled());
                request.vars().set("output.late", true);
                Thread.currentThread().interrupt();
            }
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        long startedNanos = System.nanoTime();
        ExecutionResult result = runtime.execute(
                compile(components, componentNode("slow-node", "slow", new ResiliencePolicy(50, 0, 0))),
                Map.of(), options());
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);

        assertTrue(started.await(1, TimeUnit.SECONDS));
        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals("slow-node", result.error().nodeId());
        assertTrue(interrupted.get());
        assertTrue(cancellationObserved.get());
        assertEquals(Map.of(), result.output());
        assertTrue(elapsedMs < 2_000);
    }

    @Test
    void interruptWhileWaitingForTimedAttemptMapsCancelled() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean attemptInterrupted = new AtomicBoolean();
        MutableComponentRegistry components = registry(action("slow", request -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                attemptInterrupted.set(true);
                Thread.currentThread().interrupt();
            }
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);
        AtomicReference<ExecutionResult> captured = new AtomicReference<>();
        Thread runner = Thread.ofPlatform().unstarted(() -> captured.set(runtime.execute(
                compile(components, componentNode(
                        "slow-node", "slow", new ResiliencePolicy(5_000, 0, 0))),
                Map.of(), options())));

        runner.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));
        runner.interrupt();
        runner.join(2_000);

        assertFalse(runner.isAlive());
        assertTrue(attemptInterrupted.get());
        assertEquals(ExecutionStatus.CANCELLED, captured.get().status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, captured.get().error().code());
        assertEquals("slow-node", captured.get().error().nodeId());
    }

    @Test
    void escapedAttemptObservationWarnsWithNodeAndComponentName() throws Exception {
        List<LogRecord> warnings = new ArrayList<>();
        Logger escapeLogger = Logger.getLogger(
                "com.yicore.runtime.execute.ComponentNodeExecutor");
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record);
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        capture.setLevel(Level.ALL);
        escapeLogger.addHandler(capture);
        escapeLogger.setLevel(Level.ALL);
        MutableComponentRegistry components = registry(action("stubborn", request -> {
            // 忽略 future.cancel(true) 的中断，模拟超时后不肯终止的组件。
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_000);
            while (System.nanoTime() < until) {
                Thread.yield();
            }
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);
        try {
            ExecutionResult result = runtime.execute(
                    compile(components, componentNode("stubborn-node", "stubborn",
                            new ResiliencePolicy(50, 0, 0))),
                    Map.of(), options());

            assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        } finally {
            escapeLogger.removeHandler(capture);
            escapeLogger.setLevel(null);
        }

        assertTrue(warnings.stream().anyMatch(record ->
                record.getLevel() == Level.WARNING
                        && String.valueOf(record.getMessage()).contains("escaped")
                        && Arrays.asList(record.getParameters()).contains("stubborn-node")
                        && Arrays.asList(record.getParameters()).contains("stubborn")),
                () -> "expected escape WARNING, got " + warnings);
    }

    private static RuntimeFailure retryableFailure(String nodeId, String componentCode) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                "private retry detail",
                nodeId,
                componentCode,
                ErrorCategory.COMPONENT,
                true,
                Map.of("private", true),
                List.of()
        ));
    }

    private static long count(ExecutionResult result, TraceEventType type) {
        return result.trace().stream().filter(event -> event.type() == type).count();
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
