/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.yicore.runtime.execute.LoopTestSupport.action;
import static com.yicore.runtime.execute.LoopTestSupport.compile;
import static com.yicore.runtime.execute.LoopTestSupport.componentNode;
import static com.yicore.runtime.execute.LoopTestSupport.forNode;
import static com.yicore.runtime.execute.LoopTestSupport.options;
import static com.yicore.runtime.execute.LoopTestSupport.registry;
import static com.yicore.runtime.execute.LoopTestSupport.runtime;
import static com.yicore.runtime.execute.LoopTestSupport.thenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class ForExecutionTest {

    @Test
    void literalTimesRunsExpectedRoundsWithReadOnlyIndexAndNumberThenRemovesScope() {
        List<List<Object>> observed = new ArrayList<>();
        MutableComponentRegistry components = registry(
                action("observe", request -> {
                    observed.add(List.of(
                            request.input().get("loop.index"),
                            request.input().get("loop.number")
                    ));
                    return VoidResult.INSTANCE;
                }),
                action("after", request -> {
                    assertFalse(request.input().contains("loop.index"));
                    assertFalse(request.input().contains("loop.number"));
                    assertNull(request.input().get("loop.index"));
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, thenNode("root",
                        forNode("loop", 3, componentNode("body", "observe")),
                        componentNode("after-loop", "after"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(List.of(List.of(0, 1), List.of(1, 2), List.of(2, 3)), observed);
        assertEquals(3, count(result, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(3, count(result, TraceEventType.LOOP_ITERATION_FINISHED));
        assertEquals(List.of("SUCCESS", "SUCCESS", "SUCCESS"), outcomes(result));
    }

    @Test
    void pathTimesUsesSafeContextPathAndSupportsIntegralNumberBoundaries() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, forNode("loop", "$.input.settings.times", componentNode("body", "count"))),
                Map.of("settings", Map.of("times", new BigDecimal("2.000"))),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(2, calls.get());
    }

    @Test
    void zeroTimesDoesNotStartBodyOrEmitIterationTrace() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, forNode("loop", 0, componentNode("body", "count"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(0, calls.get());
        assertEquals(0, count(result, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(0, count(result, TraceEventType.LOOP_ITERATION_FINISHED));
        assertEquals(0, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_STARTED)
                .filter(event -> "body".equals(event.nodeId()))
                .count());
    }

    @ParameterizedTest
    @MethodSource("invalidPathTimes")
    void invalidPathTimesFailsWithStableLoopError(Object times) {
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        TreeChainRuntime runtime = runtime(components);
        Map<String, Object> input = new LinkedHashMap<>();
        if (times != Missing.VALUE) {
            input.put("times", times);
        }

        ExecutionResult result = runtime.execute(
                compile(runtime, forNode("loop", "$.input.times", componentNode("body", "noop"))),
                input,
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP, result.error().code());
        assertEquals("loop", result.error().nodeId());
        assertEquals("Loop value is invalid", result.error().message());
        assertFalse(result.error().message().contains("java."));
        assertEquals(0, count(result, TraceEventType.LOOP_ITERATION_STARTED));
    }

    static Stream<Object> invalidPathTimes() {
        return Stream.of(
                -1,
                new BigDecimal("1.5"),
                new BigInteger("2147483648"),
                "2",
                true,
                null,
                Missing.VALUE
        );
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationBeforeNextRoundStopsWithoutStartingAnotherIterationAndClosesScope(boolean inline) {
        CancellationSource cancellation = new CancellationSource();
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("cancel", request -> {
            assertEquals(calls.get(), request.input().get("loop.index"));
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, forNode("loop", 3, componentNode("body", "cancel"))),
                Map.of(),
                new ExecutionOptions(null, event -> {
                    if (event.type() == TraceEventType.LOOP_ITERATION_FINISHED) cancellation.cancel("stop");
                }, cancellation, LoopTestSupport.fixedClock(), inline ? Runnable::run : null, null)
        );

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(1, calls.get());
        assertEquals(1, count(result, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(List.of("SUCCESS"), outcomes(result));
    }

    @Test
    void contextSizeBudgetIsStillEnforcedInsideLoopWithoutCommittingOversizedRound() {
        MutableComponentRegistry components = registry(action("write", request -> {
            request.vars().set("output.large", "x".repeat(2_000));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits tiny = new ExecutionLimits(
                defaults.timeoutMs(), defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), 500
        );

        ExecutionResult result = runtime.execute(
                compile(runtime, forNode("loop", 1, componentNode("body", "write"))),
                Map.of(),
                options(new CancellationSource(), LoopTestSupport.fixedClock(), tiny)
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, result.error().code());
        assertEquals(Map.of(), result.output());
        assertEquals(List.of("FAIL"), outcomes(result));
    }

    @Test
    void iterationBudgetAllowsExactForLimitAndRejectsBeforeStartingExcessRound() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);
        ExecutionLimits limits = limitsWithIterations(2);

        ExecutionResult exact = runtime.execute(
                compile(components, forNode("exact-loop", 2, componentNode("exact-body", "count")), limits),
                Map.of(),
                options()
        );
        assertEquals(ExecutionStatus.SUCCEEDED, exact.status());
        assertEquals(2, calls.get());
        assertEquals(2, count(exact, TraceEventType.LOOP_ITERATION_STARTED));

        calls.set(0);
        ExecutionResult excess = runtime.execute(
                compile(components, forNode("excess-loop", 3, componentNode("excess-body", "count")), limits),
                Map.of(),
                options()
        );
        assertEquals(ExecutionStatus.FAILED, excess.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, excess.error().code());
        assertEquals(2, calls.get());
        assertEquals(2, count(excess, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(2, count(excess, TraceEventType.LOOP_ITERATION_FINISHED));
    }

    @Test
    void sequentialLoopsShareOneIterationBudget() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, thenNode("root",
                        forNode("first-loop", 1, componentNode("first-body", "count")),
                        forNode("second-loop", 2, componentNode("second-body", "count"))),
                        limitsWithIterations(2)),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, result.error().code());
        assertEquals("second-loop", result.error().nodeId());
        assertEquals(2, calls.get());
        assertEquals(2, count(result, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(2, count(result, TraceEventType.LOOP_ITERATION_FINISHED));
    }

    private static ExecutionLimits limitsWithIterations(int maxIterations) {
        ExecutionLimits defaults = ExecutionLimits.defaults();
        return new ExecutionLimits(
                defaults.timeoutMs(), maxIterations, defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
    }

    private static long count(ExecutionResult result, TraceEventType type) {
        return result.trace().stream().filter(event -> event.type() == type).count();
    }

    private static List<Object> outcomes(ExecutionResult result) {
        return result.trace().stream()
                .filter(event -> event.type() == TraceEventType.LOOP_ITERATION_FINISHED)
                .map(event -> event.details().get("outcome"))
                .toList();
    }

    private enum Missing {
        VALUE
    }
}
