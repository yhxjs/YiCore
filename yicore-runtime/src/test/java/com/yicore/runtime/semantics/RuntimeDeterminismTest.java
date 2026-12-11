/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.semantics;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.MergePolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static com.yicore.runtime.semantics.RuntimeIrFixture.action;
import static com.yicore.runtime.semantics.RuntimeIrFixture.componentNode;
import static com.yicore.runtime.semantics.RuntimeIrFixture.harness;
import static com.yicore.runtime.semantics.RuntimeIrFixture.variable;
import static com.yicore.runtime.semantics.RuntimeIrFixture.whenNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class RuntimeDeterminismTest {
    private static final int RUNS = 100;

    @Test
    void parallelSuccessOutputIsIdenticalAcrossOneHundredRandomizedSchedules() {
        CyclicBarrier branchesReady = new CyclicBarrier(2);
        AtomicInteger round = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(
                action("left", Set.of("output.value"), request -> {
                    branchesReady.await(2, TimeUnit.SECONDS);
                    randomizedDelay(round.get(), 0);
                    request.vars().set("output.value", "left");
                    return VoidResult.INSTANCE;
                }),
                action("right", Set.of("output.value"), request -> {
                    branchesReady.await(2, TimeUnit.SECONDS);
                    randomizedDelay(round.get(), 1);
                    request.vars().set("output.value", "right");
                    return VoidResult.INSTANCE;
                })
        );
        CompiledChain chain = harness.compile(
                "deterministic-success",
                "1",
                whenNode("parallel", "ALL", "WAIT_ALL",
                        componentNode("left-node", "left"), componentNode("right-node", "right")),
                List.of(variable("output.value", MergePolicy.LIST)),
                com.yicore.runtime.ir.ExecutionLimits.defaults()
        );

        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            for (int run = 0; run < RUNS; run++) {
                round.set(run);
                ExecutionResult result = harness.execute(chain, Map.of());

                assertEquals(ExecutionStatus.SUCCEEDED, result.status(), "run " + run);
                assertEquals(Map.of("value", List.of("left", "right")), result.output(), "run " + run);
            }
        });
    }

    @Test
    void parallelPrimaryErrorIsIdenticalAcrossOneHundredRandomizedSchedules() {
        CyclicBarrier branchesReady = new CyclicBarrier(2);
        AtomicInteger round = new AtomicInteger();
        RuntimeIrFixture.Harness harness = harness(
                action("first", request -> {
                    branchesReady.await(2, TimeUnit.SECONDS);
                    randomizedDelay(round.get(), 0);
                    throw new IllegalStateException("first private failure");
                }),
                action("second", request -> {
                    branchesReady.await(2, TimeUnit.SECONDS);
                    randomizedDelay(round.get(), 1);
                    throw new IllegalArgumentException("second private failure");
                })
        );
        CompiledChain chain = harness.compile(whenNode(
                "parallel",
                "ALL",
                "WAIT_ALL",
                componentNode("first-node", "first"),
                componentNode("second-node", "second")
        ));

        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            for (int run = 0; run < RUNS; run++) {
                round.set(run);
                ExecutionResult result = harness.execute(chain, Map.of());

                assertEquals(ExecutionStatus.FAILED, result.status(), "run " + run);
                assertEquals(ErrorCodes.COMPONENT_FAILED, result.error().code(), "run " + run);
                assertEquals("first-node", result.error().nodeId(), "run " + run);
                assertEquals(1, result.error().suppressedErrors().size(), "run " + run);
                assertEquals("second-node", result.error().suppressedErrors().getFirst().nodeId(),
                        "run " + run);
            }
        });
    }

    private static void randomizedDelay(int round, int branchIndex) {
        boolean longDelay = Math.floorMod(round, 2) == branchIndex;
        long jitter = ThreadLocalRandom.current().nextLong(1_000, 30_000);
        LockSupport.parkNanos((longDelay ? 300_000 : 10_000) + jitter);
    }
}
