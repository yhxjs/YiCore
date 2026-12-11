/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.yicore.runtime.execute.LoopTestSupport.action;
import static com.yicore.runtime.execute.LoopTestSupport.compile;
import static com.yicore.runtime.execute.LoopTestSupport.component;
import static com.yicore.runtime.execute.LoopTestSupport.componentNode;
import static com.yicore.runtime.execute.LoopTestSupport.options;
import static com.yicore.runtime.execute.LoopTestSupport.registry;
import static com.yicore.runtime.execute.LoopTestSupport.rule;
import static com.yicore.runtime.execute.LoopTestSupport.runtime;
import static com.yicore.runtime.execute.LoopTestSupport.thenNode;
import static com.yicore.runtime.execute.LoopTestSupport.whileComponent;
import static com.yicore.runtime.execute.LoopTestSupport.whileExpression;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WhileExecutionTest {

    @Test
    void falseInitiallyDoesNotStartBodyOrConsumeIteration() {
        AtomicInteger bodyCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(action("body", request -> {
            bodyCalls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, whileExpression("loop", rule("$.input.ready", "EQ", true),
                        componentNode("body-node", "body"))),
                Map.of("ready", false),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(0, bodyCalls.get());
        assertEquals(0, count(result, TraceEventType.LOOP_ITERATION_STARTED));
    }

    @Test
    void embeddedConditionReadsCurrentContextBeforeEveryRound() {
        List<Integer> indexes = new ArrayList<>();
        MutableComponentRegistry components = registry(
                action("init", request -> {
                    request.vars().set("vars.counter", 0);
                    return VoidResult.INSTANCE;
                }),
                action("increment", request -> {
                    indexes.add(request.input().get("loop.index", Integer.class));
                    int current = request.input().get("vars.counter", Integer.class);
                    request.vars().set("vars.counter", current + 1);
                    request.vars().set("output.count", current + 1);
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, thenNode("root",
                        componentNode("init-node", "init"),
                        whileExpression("loop", rule("$.vars.counter", "LT", 3),
                                componentNode("body-node", "increment")))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("count", 3), result.output());
        assertEquals(List.of(0, 1, 2), indexes);
        assertEquals(3, count(result, TraceEventType.LOOP_ITERATION_STARTED));
        assertEquals(List.of("SUCCESS", "SUCCESS", "SUCCESS"), outcomes(result));
    }

    @Test
    void conditionComponentExecutesFreshOnEveryEvaluation() {
        AtomicInteger conditionCalls = new AtomicInteger();
        AtomicInteger bodyCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION,
                        request -> new BooleanResult(conditionCalls.incrementAndGet() <= 2)),
                action("body", request -> {
                    bodyCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, whileComponent("loop", componentNode("condition-node", "condition"),
                        componentNode("body-node", "body"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(3, conditionCalls.get());
        assertEquals(2, bodyCalls.get());
        assertEquals(3, result.trace().stream()
                .filter(event -> event.type() == TraceEventType.NODE_STARTED)
                .filter(event -> "condition-node".equals(event.nodeId()))
                .count());
    }

    @Test
    void loopLimitFailsBeforeStartingExcessBody() {
        AtomicInteger conditionCalls = new AtomicInteger();
        AtomicInteger bodyCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, request -> {
                    conditionCalls.incrementAndGet();
                    return new BooleanResult(true);
                }),
                action("body", request -> {
                    bodyCalls.incrementAndGet();
                    return VoidResult.INSTANCE;
                })
        );
        ExecutionLimits defaults = ExecutionLimits.defaults();
        ExecutionLimits twoIterations = new ExecutionLimits(
                defaults.timeoutMs(), 2, defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
        CompiledChain chain = compile(components,
                whileComponent("loop", componentNode("condition-node", "condition"),
                        componentNode("body-node", "body")), twoIterations);
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(chain, Map.of(), options());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, result.error().code());
        assertEquals("loop", result.error().nodeId());
        assertEquals(3, conditionCalls.get());
        assertEquals(2, bodyCalls.get());
        assertEquals(2, count(result, TraceEventType.LOOP_ITERATION_STARTED));
    }

    @Test
    void cancellationIsCheckedBeforeNextCondition() {
        CancellationSource cancellation = new CancellationSource();
        AtomicInteger conditionCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, request -> {
                    conditionCalls.incrementAndGet();
                    return new BooleanResult(true);
                }),
                action("cancel", request -> {
                    cancellation.cancel("stop");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(runtime, whileComponent("loop", componentNode("condition-node", "condition"),
                        componentNode("body-node", "cancel"))),
                Map.of(),
                options(cancellation, LoopTestSupport.fixedClock(), null)
        );

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(1, conditionCalls.get());
        assertEquals(1, count(result, TraceEventType.LOOP_ITERATION_STARTED));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deadlineIsCheckedBeforeNextCondition(boolean inline) {
        MutableClock clock = new MutableClock(LoopTestSupport.NOW);
        AtomicInteger conditionCalls = new AtomicInteger();
        MutableComponentRegistry components = registry(
                component("condition", ComponentKind.CONDITION, request -> {
                    conditionCalls.incrementAndGet();
                    return new BooleanResult(true);
                }),
                action("body", request -> VoidResult.INSTANCE)
        );
        ExecutionLimits defaults = ExecutionLimits.defaults();
        // 组件执行完成后再推进模拟时钟，验证下一次条件求值前的期限检查。
        ExecutionLimits simulatedDeadline = new ExecutionLimits(
                60_000, defaults.maxIterations(), defaults.maxParallelism(), defaults.maxDepth(),
                defaults.maxNodeExecutions(), defaults.maxContextBytes()
        );
        CompiledChain chain = compile(components,
                whileComponent("loop", componentNode("condition-node", "condition"),
                        componentNode("body-node", "body")), simulatedDeadline);
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                chain,
                Map.of(),
                new ExecutionOptions(null, event -> {
                    if (event.type() == TraceEventType.LOOP_ITERATION_FINISHED) clock.advanceMillis(60_001);
                }, new CancellationSource(), clock, inline ? Runnable::run : null, null)
        );

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals("loop", result.error().nodeId());
        assertEquals(1, conditionCalls.get());
        assertEquals(1, count(result, TraceEventType.LOOP_ITERATION_STARTED));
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

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void advanceMillis(long milliseconds) {
            current = current.plusMillis(milliseconds);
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
            return current;
        }
    }
}
