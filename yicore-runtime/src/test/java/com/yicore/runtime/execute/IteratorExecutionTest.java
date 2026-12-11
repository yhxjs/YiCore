/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.yicore.runtime.execute.LoopTestSupport.action;
import static com.yicore.runtime.execute.LoopTestSupport.compile;
import static com.yicore.runtime.execute.LoopTestSupport.componentNode;
import static com.yicore.runtime.execute.LoopTestSupport.iteratorNode;
import static com.yicore.runtime.execute.LoopTestSupport.options;
import static com.yicore.runtime.execute.LoopTestSupport.registry;
import static com.yicore.runtime.execute.LoopTestSupport.runtime;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IteratorExecutionTest {

    @Test
    void iteratesListWithReadOnlyLoopValuesAliasesAndRemovesEachScope() {
        List<List<Object>> observed = new ArrayList<>();
        MutableComponentRegistry components = registry(action("observe", request -> {
            observed.add(List.of(
                    request.input().get("loop.item"),
                    request.input().get("loop.index"),
                    request.input().get("loop.number"),
                    request.input().get("loop.entry"),
                    request.input().get("loop.position")
            ));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, iteratorNode("loop", "$.input.items", "entry", "position",
                        componentNode("body", "observe"))),
                Map.of("items", List.of("a", "b")),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(List.of(
                List.of("a", 0, 1, "a", 0),
                List.of("b", 1, 2, "b", 1)
        ), observed);
        assertEquals(2, count(result, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(List.of("SUCCESS", "SUCCESS"), outcomes(result));
    }

    @Test
    void normalizesObjectAndPrimitiveArraysFromInput() {
        List<Object> observed = new ArrayList<>();
        MutableComponentRegistry components = registry(action("observe", request -> {
            observed.add(request.input().get("loop.item"));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult objects = runtime.execute(
                compile(runtime, iteratorNode("object-loop", "$.input.items", null, null,
                        componentNode("object-body", "observe"))),
                Map.of("items", new String[]{"x", "y"}),
                options()
        );
        ExecutionResult primitives = runtime.execute(
                compile(runtime, iteratorNode("primitive-loop", "$.input.items", null, null,
                        componentNode("primitive-body", "observe"))),
                Map.of("items", new int[]{1, 2}),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, objects.status());
        assertEquals(ExecutionStatus.SUCCEEDED, primitives.status());
        assertEquals(List.of("x", "y", 1, 2), observed);
    }

    @Test
    void materializesCollectionsAndFiniteIterableInTheirIterationOrder() {
        List<Object> observed = new ArrayList<>();
        MutableComponentRegistry components = registry(action("observe", request -> {
            observed.add(request.input().get("loop.item"));
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);
        Iterable<Integer> finite = () -> List.of(5, 6).iterator();

        for (Object source : List.of(
                new LinkedHashSet<>(List.of("a", "b")),
                new ArrayDeque<>(List.of(3, 4)),
                finite
        )) {
            ExecutionResult result = runtime.execute(
                    compile(runtime, iteratorNode("loop", "$.input.items", null, null,
                            componentNode("body", "observe"))),
                    Map.of("items", source),
                    options()
            );
            assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        }

        assertEquals(List.of("a", "b", 3, 4, 5, 6), observed);
    }

    @Test
    void unboundedIterableStopsAtHardIterationLimitWithStableError() {
        AtomicInteger produced = new AtomicInteger();
        Iterable<Integer> unbounded = () -> new Iterator<>() {
            @Override
            public boolean hasNext() {
                return true;
            }

            @Override
            public Integer next() {
                return produced.getAndIncrement();
            }
        };
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, iteratorNode("loop", "$.input.items", null, null,
                        componentNode("body", "noop"))),
                Map.of("items", unbounded),
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_INPUT_LIMIT, result.error().code());
        assertTrue(produced.get() > 0);
        assertTrue(produced.get() <= ExecutionLimits.hardMax().maxIterations());
        assertEquals(0, count(result, TraceEventType.LOOP_ITERATION_STARTED));
    }

    @Test
    void emptyListIsNoOpWithoutBodyOrIterationTrace() {
        MutableComponentRegistry components = registry(action("fail", request -> {
            throw new AssertionError("body must not run");
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, iteratorNode("loop", "$.input.items", null, null,
                        componentNode("body", "fail"))),
                Map.of("items", List.of()),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(0, count(result, TraceEventType.LOOP_ITERATION_STARTED));
    }

    @ParameterizedTest
    @MethodSource("invalidSources")
    void nullMissingOrWrongSourceTypeFailsStably(Object source) {
        MutableComponentRegistry components = registry(action("noop", request -> VoidResult.INSTANCE));
        TreeChainRuntime runtime = runtime(components);
        Map<String, Object> input = new java.util.LinkedHashMap<>();
        if (source != Missing.VALUE) {
            input.put("items", source);
        }

        ExecutionResult result = runtime.execute(
                compile(runtime, iteratorNode("loop", "$.input.items", null, null,
                        componentNode("body", "noop"))),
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

    @Test
    void iterationBudgetAllowsExactIteratorLimitAndRejectsBeforeStartingExcessItem() {
        AtomicInteger calls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);
        ExecutionLimits limits = limitsWithIterations(2);

        ExecutionResult exact = runtime.execute(
                compile(components, iteratorNode("exact-loop", "$.input.items", null, null,
                        componentNode("exact-body", "count")), limits),
                Map.of("items", List.of("a", "b")),
                options()
        );
        assertEquals(ExecutionStatus.SUCCEEDED, exact.status());
        assertEquals(2, calls.get());
        assertEquals(2, count(exact, TraceEventType.LOOP_ITERATION_STARTED));

        calls.set(0);
        ExecutionResult excess = runtime.execute(
                compile(components, iteratorNode("excess-loop", "$.input.items", null, null,
                        componentNode("excess-body", "count")), limits),
                Map.of("items", List.of("a", "b", "c")),
                options()
        );
        assertEquals(ExecutionStatus.FAILED, excess.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, excess.error().code());
        assertEquals(2, calls.get());
        assertEquals(2, count(excess, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(2, count(excess, TraceEventType.LOOP_ITERATION_FINISHED));
    }

    static Stream<Object> invalidSources() {
        return Stream.of(null, Missing.VALUE, 7, "items", Map.of("a", 1));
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
