/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.error.RuntimeFailure;

import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

final class ScriptPortInvocation {
    private static final long WAIT_SLICE_MS = 25;
    private static final long CANCEL_GRACE_MS = 5_500;

    private ScriptPortInvocation() {
    }

    static <T> T invoke(
            Callable<T> invocation,
            CompiledNode node,
            NodeExecutionContext context
    ) throws Throwable {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicBoolean invocationClaimed = new AtomicBoolean();
        FutureTask<T> future = new FutureTask<>(() -> {
            if (!invocationClaimed.compareAndSet(false, true)) {
                return null;
            }
            try {
                return invocation.call();
            } finally {
                finished.countDown();
            }
        });
        try {
            Thread.startVirtualThread(future);
        } catch (RuntimeException failure) {
            throw new RuntimeExecutionSupport.AttemptInfrastructureFailure(failure);
        }

        try {
            while (true) {
                checkControl(node, context, future, invocationClaimed, finished);
                try {
                    T result = future.get(WAIT_SLICE_MS, TimeUnit.MILLISECONDS);
                    checkControl(node, context, future, invocationClaimed, finished);
                    return result;
                } catch (TimeoutException ignored) {
                    // Recheck cancellation and the chain deadline on the next bounded slice.
                } catch (ExecutionException failure) {
                    checkControl(node, context, future, invocationClaimed, finished);
                    throw failure.getCause();
                } catch (CancellationException failure) {
                    checkControl(node, context, future, invocationClaimed, finished);
                    throw failure;
                }
            }
        } catch (InterruptedException failure) {
            cancel(future, invocationClaimed, finished);
            Thread.interrupted();
            Thread.currentThread().interrupt();
            throw new RuntimeExecutionSupport.AttemptInterrupted(failure);
        }
    }

    private static void checkControl(
            CompiledNode node,
            NodeExecutionContext context,
            FutureTask<?> future,
            AtomicBoolean invocationClaimed,
            CountDownLatch finished
    ) {
        try {
            if (!context.cleanup()) {
                context.cancellation().throwIfCancelled(node.sourceNodeId());
            }
            context.deadline().throwIfExpired(node.sourceNodeId());
        } catch (RuntimeFailure failure) {
            cancel(future, invocationClaimed, finished);
            throw failure;
        }
    }

    private static void cancel(
            FutureTask<?> future,
            AtomicBoolean invocationClaimed,
            CountDownLatch finished
    ) {
        future.cancel(true);
        if (invocationClaimed.compareAndSet(false, true)) {
            finished.countDown();
        }
        try {
            finished.await(CANCEL_GRACE_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }
}
