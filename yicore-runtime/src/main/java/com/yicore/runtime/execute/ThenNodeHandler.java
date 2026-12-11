/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.ir.NodeType;

import java.util.Objects;
import java.util.Set;

final class ThenNodeHandler implements RuntimeNodeHandler {
    private final NodeExecutor nodeExecutor;

    ThenNodeHandler(NodeExecutor nodeExecutor) {
        this.nodeExecutor = Objects.requireNonNull(nodeExecutor, "nodeExecutor");
    }

    @Override
    public Set<NodeType> types() {
        return Set.of(NodeType.THEN);
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        Object result = null;
        for (CompiledNode child : node.children()) {
            result = nodeExecutor.execute(child, context);
        }
        return result;
    }
}
