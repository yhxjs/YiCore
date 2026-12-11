/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.budget.ExecutionBudget;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.runtime.value.CanonicalJsonSize;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class NodeExecutionContextTest {
    @Test
    void accountsForBodyCleanupAndSubsequentBodyResultsAcrossViews() {
        NodeExecutionContext body = context();
        body.putNodeResult("body", "a".repeat(800));
        NodeExecutionContext cleanup = body.cleanupView();
        assertSame(cleanup, cleanup.cleanupView());
        assertAccountedSize(cleanup);

        cleanup.putNodeResult("cleanup", "b".repeat(600));
        assertAccountedSize(body);
        body.putNodeResult("after", "c".repeat(400));
        assertAccountedSize(cleanup);
        assertEquals(body.nodeResults(), cleanup.nodeResults());
    }

    @Test
    void overwritesAndRemovesResultsAcrossCleanupViews() {
        NodeExecutionContext body = context();
        NodeExecutionContext cleanup = body.cleanupView();
        body.putNodeResult("shared", "a".repeat(800));
        cleanup.putNodeResult("shared", Map.of("中文", List.of("替换", 1)));
        assertAccountedSize(body);
        body.putNodeResult("shared", null);
        assertEquals(Map.of(), cleanup.nodeResults());
        assertAccountedSize(cleanup);
    }

    @Test
    void prospectiveSizeMatchesCommittedOverwriteAndNullOrVoidRemoval() {
        NodeExecutionContext body = context();
        NodeExecutionContext cleanup = body.cleanupView();
        assertCommitSize(body, "shared", "a".repeat(800), true);
        assertCommitSize(cleanup, "shared", "较小的结果", true);
        assertCommitSize(body, "shared", null, true);
        assertCommitSize(cleanup, "shared", "new", true);
        assertCommitSize(body, "shared", null, false);
        assertEquals(Map.of(), cleanup.nodeResults());
    }

    @Test
    void independentlyCreatedContextsKeepResultsAndAccountingIsolated() {
        NodeExecutionContext first = context();
        NodeExecutionContext second = context();
        first.cleanupView().putNodeResult("body", "a".repeat(800));
        assertEquals(Map.of(), second.nodeResults());
        assertAccountedSize(first);
        assertAccountedSize(second);
    }

    private static void assertCommitSize(
            NodeExecutionContext context, String nodeId, Object result, boolean hasResult
    ) {
        DefaultExecutionContext staged = DefaultExecutionContext.branch(context.context().snapshot(), nodeId, 0);
        long prospectiveBytes = context.prospectiveExecutionStateBytes(nodeId, staged, result, hasResult);
        long serializedProspectiveBytes = CanonicalJsonSize.utf8Bytes(
                context.prospectiveExecutionState(nodeId, staged, result, hasResult), nodeId);
        context.commitComponent(nodeId, staged, result, hasResult);
        assertEquals(serializedStateBytes(context), prospectiveBytes);
        assertEquals(serializedStateBytes(context), serializedProspectiveBytes);
    }

    private static void assertAccountedSize(NodeExecutionContext context) {
        assertEquals(serializedStateBytes(context), context.prospectiveExecutionStateBytes(
                "next", (DefaultExecutionContext) context.context(), null, false));
    }

    private static long serializedStateBytes(NodeExecutionContext context) {
        Map<String, Object> state = new LinkedHashMap<>(context.context().snapshot().values());
        state.put("nodeResults", context.nodeResults());
        return CanonicalJsonSize.utf8Bytes(state, "next");
    }

    private static NodeExecutionContext context() {
        ExecutionLimits limits = ExecutionLimits.defaults();
        ExecutionOptions options = ExecutionOptions.defaults();
        ExecutionBudget budget = new ExecutionBudget(limits);
        CompiledChain chain = new CompiledChain("test", "Test", "1", null, List.of(), limits, "test");
        return new NodeExecutionContext("test", chain,
                new DefaultExecutionContext(Map.of(), Map.of(), Map.of()), budget, budget.rootPath(),
                options, TraceSink.noop(), new MutableComponentRegistry(), null, options.cancellationToken(),
                Deadline.after(Duration.ofSeconds(30), options.clock()));
    }
}
