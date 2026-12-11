/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.semantics;

import com.yicore.runtime.ir.NodeDefinition;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.ExecutionLimits;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.yicore.runtime.semantics.RuntimeIrFixture.action;
import com.yicore.runtime.compile.ComponentDefinition;
import com.yicore.runtime.compile.ComponentInvocation;
import com.yicore.runtime.contract.FieldSchema;
import static com.yicore.runtime.semantics.RuntimeIrFixture.componentNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.document;
import static com.yicore.runtime.semantics.RuntimeIrFixture.forNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.harness;
import static com.yicore.runtime.semantics.RuntimeIrFixture.options;
import static com.yicore.runtime.semantics.RuntimeIrFixture.thenNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeResourceLimitTest {

    @TestFactory
    Stream<DynamicTest> enforcesEveryRuntimeResourceLimit() {
        return Stream.of(
                DynamicTest.dynamicTest("timeout / deadline stops before node execution", this::timeoutLimit),
                DynamicTest.dynamicTest("maxIterations / excess round is rejected", this::iterationLimit),
                DynamicTest.dynamicTest("maxParallelism / active branches are capped", this::parallelismLimit),
                DynamicTest.dynamicTest("maxDepth / child root is rejected", this::depthLimit),
                DynamicTest.dynamicTest("maxNodeExecutions / excess node is rejected", this::nodeLimit),
                DynamicTest.dynamicTest("maxContextBytes / oversized input is rejected", this::contextLimit)
        );
    }

    private void timeoutLimit() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        ExecutionLimits limits = limits(1, 10, 1, 10, 10, 1_000_000);
        CompiledChain chain = harness.compile(
                "timeout-chain", "1", componentNode("root", "noop"), List.of(), limits
        );

        ExecutionResult result = harness.runtime().execute(
                chain,
                Map.of(),
                options(new CancellationSource(), new ExpiringClock(), null, null)
        );

        assertEquals(ExecutionStatus.TIMED_OUT, result.status());
        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, result.error().code());
        assertEquals(0, calls.get());
    }

    private void iterationLimit() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        CompiledChain chain = harness.compile(
                "iteration-chain",
                "1",
                forNode("loop", 2, componentNode("body", "count")),
                List.of(),
                limits(30_000, 1, 1, 10, 20, 1_000_000)
        );

        ExecutionResult result = harness.execute(chain, Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_LOOP_LIMIT, result.error().code());
        assertEquals("loop", result.error().nodeId());
        assertEquals(1, calls.get());
    }

    private void parallelismLimit() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        CyclicBarrier pair = new CyclicBarrier(2);
        RuntimeIrFixture.Harness harness = harness(action("work", request -> {
            int current = active.incrementAndGet();
            maximum.accumulateAndGet(current, Math::max);
            try {
                pair.await(2, TimeUnit.SECONDS);
                calls.incrementAndGet();
            } finally {
                active.decrementAndGet();
            }
            return VoidResult.INSTANCE;
        }));
        CompiledChain chain = harness.compile(
                "parallel-chain",
                "1",
                whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("one", "work"), componentNode("two", "work"),
                        componentNode("three", "work"), componentNode("four", "work")),
                List.of(),
                limits(30_000, 10, 2, 10, 20, 1_000_000)
        );

        ExecutionResult result = harness.execute(chain, Map.of());

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(2, maximum.get());
        assertEquals(4, calls.get());
    }

    private void depthLimit() {
        RuntimeIrFixture.Harness harness = harness(
                (code, version) -> "child".equals(code) && "1".equals(version)
                        ? new ComponentDefinition(new ComponentInvocation("child", "1", new FieldSchema(Map.of("type", "object")), new FieldSchema(Map.of("type", "object"))), document("child", "1", componentNode("child-root", "noop")))
                        : null,
                null,
                action("noop", request -> VoidResult.INSTANCE)
        );
        CompiledChain chain = harness.compile(
                "parent",
                "1",
                new com.fasterxml.jackson.databind.ObjectMapper().convertValue(Map.of("id", "invoke", "type", "COMPONENT_REF", "componentRef", Map.of("code", "child", "version", "1")), NodeDefinition.class),
                List.of(),
                limits(30_000, 10, 1, 1, 20, 1_000_000)
        );

        ExecutionResult result = harness.execute(chain, Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_DEPTH_LIMIT, result.error().code());
        assertEquals("invoke", result.error().nodeId());
    }

    private void nodeLimit() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("count", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        CompiledChain chain = harness.compile(
                "node-chain",
                "1",
                thenNode("root", componentNode("first", "count"), componentNode("second", "count")),
                List.of(),
                limits(30_000, 10, 1, 10, 2, 1_000_000)
        );

        ExecutionResult result = harness.execute(chain, Map.of());

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_NODE_LIMIT, result.error().code());
        assertEquals("second", result.error().nodeId());
        assertEquals(1, calls.get());
    }

    private void contextLimit() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(action("noop", request -> {
            calls.incrementAndGet();
            return VoidResult.INSTANCE;
        }));
        CompiledChain chain = harness.compile(
                "context-chain",
                "1",
                componentNode("root", "noop"),
                List.of(),
                limits(30_000, 10, 1, 10, 10, 300)
        );

        ExecutionResult result = harness.execute(chain, Map.of("large", "x".repeat(2_000)));

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CONTEXT_LIMIT, result.error().code());
        assertEquals(0, calls.get());
    }

    private static ExecutionLimits limits(
            long timeoutMs,
            int maxIterations,
            int maxParallelism,
            int maxDepth,
            int maxNodeExecutions,
            long maxContextBytes
    ) {
        return new ExecutionLimits(
                timeoutMs,
                maxIterations,
                maxParallelism,
                maxDepth,
                maxNodeExecutions,
                maxContextBytes
        );
    }

    private static final class ExpiringClock extends Clock {
        private final AtomicInteger calls = new AtomicInteger();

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
            return calls.incrementAndGet() >= 3
                    ? RuntimeIrFixture.NOW.plusMillis(2)
                    : RuntimeIrFixture.NOW;
        }
    }
}
