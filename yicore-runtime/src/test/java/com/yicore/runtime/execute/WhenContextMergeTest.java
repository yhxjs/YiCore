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
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import static com.yicore.runtime.execute.WhenTestSupport.action;
import static com.yicore.runtime.execute.WhenTestSupport.await;
import static com.yicore.runtime.execute.WhenTestSupport.compile;
import static com.yicore.runtime.execute.WhenTestSupport.componentNode;
import static com.yicore.runtime.execute.WhenTestSupport.options;
import static com.yicore.runtime.execute.WhenTestSupport.registry;
import static com.yicore.runtime.execute.WhenTestSupport.runtime;
import static com.yicore.runtime.execute.WhenTestSupport.variable;
import static com.yicore.runtime.execute.WhenTestSupport.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhenContextMergeTest {

    @ParameterizedTest
    @MethodSource("deterministicPolicies")
    void mergePoliciesFollowIrIndexWhenCompletionOrderIsReversed(MergePolicy policy, Object expected) {
        CountDownLatch secondFinished = new CountDownLatch(1);
        MutableComponentRegistry components = registry(
                action("first", Set.of("output.value"), request -> {
                    request.vars().set("output.value", 1);
                    await(secondFinished);
                    return VoidResult.INSTANCE;
                }),
                action("second", Set.of("output.value"), request -> {
                    request.vars().set("output.value", 2);
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                                componentNode("first-node", "first"), componentNode("second-node", "second")),
                        List.of(variable("output.value", policy)), null),
                Map.of(),
                options(null, event -> {
                    if (event.type() == TraceEventType.BRANCH_FINISHED
                            && Integer.valueOf(1).equals(event.details().get("branchIndex"))) {
                        secondFinished.countDown();
                    }
                }, new CancellationSource())
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(expected, result.output().get("value"));
    }

    static Stream<Arguments> deterministicPolicies() {
        return Stream.of(
                Arguments.of(MergePolicy.FIRST, 1),
                Arguments.of(MergePolicy.LAST, 2),
                Arguments.of(MergePolicy.LIST, List.of(1, 2)),
                Arguments.of(MergePolicy.SUM, new BigDecimal("3"))
        );
    }

    @Test
    void undeclaredDuplicateWritesFailAtomicallyAtRuntime() {
        MutableComponentRegistry components = registry(
                action("first", request -> {
                    request.vars().set("output.value", 1);
                    return VoidResult.INSTANCE;
                }),
                action("second", request -> {
                    request.vars().set("output.value", 2);
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("first-node", "first"), componentNode("second-node", "second"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.FAILED, result.status());
        assertEquals(ErrorCodes.RUNTIME_WRITE_CONFLICT, result.error().code());
        assertEquals(Map.of(), result.output());
    }

    @Test
    void branchesReadOneSnapshotAndAllNonConflictingWritesMerge() {
        CountDownLatch firstSucceeded = new CountDownLatch(1);
        MutableComponentRegistry components = registry(
                action("first", request -> {
                    request.vars().set("output.first", "A");
                    return VoidResult.INSTANCE;
                }),
                action("second", request -> {
                    await(firstSucceeded);
                    assertFalse(request.input().contains("output.first"));
                    request.vars().set("output.second", "B");
                    return VoidResult.INSTANCE;
                })
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("first-node", "first"), componentNode("second-node", "second"))),
                Map.of(),
                options(null, event -> {
                    if (event.type() == TraceEventType.NODE_SUCCEEDED && "first-node".equals(event.nodeId())) {
                        firstSucceeded.countDown();
                    }
                }, new CancellationSource())
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertEquals(Map.of("first", "A", "second", "B"), result.output());
    }

    @Test
    void branchTraceContainsIndexesAndGlobalSequenceIsMonotonic() {
        MutableComponentRegistry components = registry(
                action("left", request -> VoidResult.INSTANCE),
                action("right", request -> VoidResult.INSTANCE)
        );
        TreeChainRuntime runtime = runtime(components);

        ExecutionResult result = runtime.execute(
                compile(components, whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("left-node", "left"), componentNode("right-node", "right"))),
                Map.of(),
                options()
        );

        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        List<TraceEvent> branches = result.trace().stream()
                .filter(event -> event.type() == TraceEventType.BRANCH_STARTED
                        || event.type() == TraceEventType.BRANCH_FINISHED)
                .toList();
        assertEquals(4, branches.size());
        assertEquals(Set.of(0, 1), branches.stream()
                .map(event -> (Integer) event.details().get("branchIndex"))
                .collect(java.util.stream.Collectors.toSet()));
        for (int index = 1; index < result.trace().size(); index++) {
            assertTrue(result.trace().get(index - 1).sequence() < result.trace().get(index).sequence());
        }
    }
}
