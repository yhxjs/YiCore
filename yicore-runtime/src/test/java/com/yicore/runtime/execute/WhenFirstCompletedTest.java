/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.yicore.runtime.execute.WhenTestSupport.action;
import static com.yicore.runtime.execute.WhenTestSupport.await;
import static com.yicore.runtime.execute.WhenTestSupport.awaitCancellation;
import static com.yicore.runtime.execute.WhenTestSupport.compile;
import static com.yicore.runtime.execute.WhenTestSupport.componentNode;
import static com.yicore.runtime.execute.WhenTestSupport.options;
import static com.yicore.runtime.execute.WhenTestSupport.registry;
import static com.yicore.runtime.execute.WhenTestSupport.runtime;
import static com.yicore.runtime.execute.WhenTestSupport.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhenFirstCompletedTest {

    @Test
    void firstFailureDeterminesResultAndCancelsLaterSuccess() {
        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("slow-success", request -> {
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancelled.set(request.cancellation().isCancelled());
                    }
                    request.vars().set("output.late", true);
                    return VoidResult.INSTANCE;
                }),
                action("fast-fail", request -> {
                    await(slowStarted);
                    throw new IllegalStateException("private");
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "FIRST_COMPLETED", "FAIL_FAST",
                        componentNode("slow-node", "slow-success"), componentNode("fast-node", "fast-fail"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals("fast-node", result.error().nodeId());
        assertEquals(Map.of(), result.output());
        assertTrue(cancelled.get());
    }

    @Test
    void firstSuccessDeterminesResultAndMergesOnlyWinner() {
        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("slow", request -> {
                    slowStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "slow-node");
                    } finally {
                        cancelled.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("fast", request -> {
                    await(slowStarted);
                    request.vars().set("output.winner", "fast");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "FIRST_COMPLETED", "WAIT_ALL",
                        componentNode("slow-node", "slow"), componentNode("fast-node", "fast"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("winner", "fast"), result.output());
        assertTrue(cancelled.get());
    }
}

