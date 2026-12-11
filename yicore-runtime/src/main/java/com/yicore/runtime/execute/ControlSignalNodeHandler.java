/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.ir.NodeType;

import java.util.EnumSet;
import java.util.Set;

final class ControlSignalNodeHandler implements RuntimeNodeHandler {
    @Override
    public Set<NodeType> types() {
        return EnumSet.of(NodeType.BREAK, NodeType.HALT);
    }

    @Override
    public Object execute(CompiledNode node, NodeExecutionContext context, int attempt) {
        if (node.type() == NodeType.BREAK) {
            throw new BreakSignal(node.breakTargetId());
        }
        throw new HaltSignal(
                !"FAILURE".equals(node.haltStatus()), node.sourceNodeId(), node.haltMessage());
    }
}
