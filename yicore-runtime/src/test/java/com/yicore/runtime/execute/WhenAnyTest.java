/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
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
import static com.yicore.runtime.execute.WhenTestSupport.thenNode;
import static com.yicore.runtime.execute.WhenTestSupport.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhenAnyTest {

    @Test
    void firstSuccessfulCompletionWinsAndCancelledBranchPatchIsNotMerged() {
        CountDownLatch blockerStarted = new CountDownLatch(1);
        AtomicBoolean cancellationObserved = new AtomicBoolean();
        MutableComponentRegistry components = registry(
                action("write-loser", request -> {
                    request.vars().set("output.loser", true);
                    return VoidResult.INSTANCE;
                }),
                action("block", request -> {
                    blockerStarted.countDown();
                    try {
                        awaitCancellation(request.cancellation(), "block-node");
                    } finally {
                        cancellationObserved.set(request.cancellation().isCancelled());
                    }
                    return VoidResult.INSTANCE;
                }),
                action("winner", Set.of("output.winner"), request -> {
                    await(blockerStarted);
                    request.vars().set("output.winner", "fast");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ANY", "FAIL_FAST",
                        thenNode("loser-branch", componentNode("write-loser-node", "write-loser"),
                                componentNode("block-node", "block")),
                        componentNode("winner-node", "winner"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("winner", "fast"), result.output());
        assertTrue(cancellationObserved.get());
        assertFalse(result.output().containsKey("loser"));
    }

    @Test
    void earlierFailureDoesNotPreventLaterSuccess() {
        CountDownLatch firstFailed = new CountDownLatch(1);
        MutableComponentRegistry components = registry(
                action("fail", request -> {
                    throw new IllegalStateException("private");
                }),
                action("succeed", request -> {
                    await(firstFailed);
                    request.vars().set("output.ok", true);
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ANY", "WAIT_ALL",
                        componentNode("fail-node", "fail"), componentNode("success-node", "succeed"))),
                Map.of(),
                options(null, event -> {
                    if (event.type() == TraceEventType.NODE_FAILED && "fail-node".equals(event.nodeId())) {
                        firstFailed.countDown();
                    }
                }, new CancellationSource())
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("ok", true), result.output());
    }

    @Test
    void allFailuresUseFirstIrOrderError() {
        CountDownLatch secondFailed = new CountDownLatch(1);
        MutableComponentRegistry components = registry(
                action("first", request -> {
                    await(secondFailed);
                    throw new IllegalStateException("first");
                }),
                action("second", request -> {
                    throw new IllegalStateException("second");
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ANY", "WAIT_ALL",
                        componentNode("first-node", "first"), componentNode("second-node", "second"))),
                Map.of(),
                options(null, event -> {
                    if (event.type() == TraceEventType.NODE_FAILED && "second-node".equals(event.nodeId())) {
                        secondFailed.countDown();
                    }
                }, new CancellationSource())
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code());
        assertEquals("first-node", result.error().nodeId());
        assertEquals("second-node", result.error().suppressedErrors().getFirst().nodeId());
    }

    @Test
    void externalCancellationOfAllBranchesRemainsCancelledInsteadOfInternal() {
        CountDownLatch bothStarted = new CountDownLatch(2);
        CancellationSource cancellation = new CancellationSource();
        MutableComponentRegistry components = registry(
                action("cancel", request -> {
                    bothStarted.countDown();
                    await(bothStarted);
                    cancellation.cancel("caller cancelled");
                    request.cancellation().throwIfCancelled("cancel-node");
                    return VoidResult.INSTANCE;
                }),
                action("observe-cancel", request -> {
                    bothStarted.countDown();
                    await(bothStarted);
                    awaitCancellation(request.cancellation(), "observe-node");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ANY", "WAIT_ALL",
                        componentNode("cancel-node", "cancel"),
                        componentNode("observe-node", "observe-cancel"))),
                Map.of(),
                options(null, event -> { }, cancellation)
        );

        assertEquals(ExecutionStatus.CANCELLED, result.status());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, result.error().code());
        assertEquals("cancel-node", result.error().nodeId());
    }
}
