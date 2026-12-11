/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Mutable depth state for one logical execution path. Forking snapshots the current depth so
 * child continuations inherit their parent depth while sibling paths remain independent.
 */
public /**
 * 深度预算路径：子链/子图共享同一深度上限，enter/exit 采用 CAS 进入 +
 * {@code DepthGuard} 严格逆序释放（异常路径也不漏），在栈溢出之前触发
 * {@code YC-RUNTIME-DEPTH-LIMIT}。
 */
final class BudgetPath {
    private final int maxDepth;
    private final AtomicInteger currentDepth;

    BudgetPath(int maxDepth, int initialDepth) {
        this.maxDepth = maxDepth;
        this.currentDepth = new AtomicInteger(initialDepth);
    }

    public BudgetPath fork() {
        return new BudgetPath(maxDepth, currentDepth.get());
    }

    public BudgetPath componentScope(int localMaxDepth) {
        if (localMaxDepth < 1) throw new IllegalArgumentException("localMaxDepth must be positive");
        int depth = currentDepth.get();
        return new BudgetPath(Math.min(maxDepth, depth + localMaxDepth), depth);
    }

    public int currentDepth() {
        return currentDepth.get();
    }

    public AutoCloseable enterDepth(String nodeId) {
        while (true) {
            int depth = currentDepth.get();
            if (depth >= maxDepth) {
                throw limitFailure(nodeId);
            }
            if (currentDepth.compareAndSet(depth, depth + 1)) {
                return new DepthGuard(this, depth + 1);
            }
        }
    }

    private void release(int enteredDepth) {
        if (!currentDepth.compareAndSet(enteredDepth, enteredDepth - 1)) {
            throw new IllegalStateException("Depth guards must close in reverse entry order");
        }
    }

    private RuntimeFailure limitFailure(String nodeId) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_DEPTH_LIMIT,
                "Execution depth limit exceeded",
                nodeId,
                null,
                ErrorCategory.LIMIT,
                false,
                Map.of("limit", maxDepth),
                List.of()
        ));
    }

    private static final class DepthGuard implements AutoCloseable {
        private final AtomicInteger state = new AtomicInteger();
        private final BudgetPath path;
        private final int enteredDepth;

        private DepthGuard(BudgetPath path, int enteredDepth) {
            this.path = Objects.requireNonNull(path, "path");
            this.enteredDepth = enteredDepth;
        }

        @Override
        public void close() {
            if (!state.compareAndSet(0, 1)) {
                return;
            }
            try {
                path.release(enteredDepth);
                state.set(2);
            } catch (RuntimeException exception) {
                state.set(0);
                throw exception;
            }
        }
    }
}
