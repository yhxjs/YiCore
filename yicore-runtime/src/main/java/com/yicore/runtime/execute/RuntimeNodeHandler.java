/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.ir.NodeType;

import java.util.Set;

interface RuntimeNodeHandler {
    Set<NodeType> types();

    Object execute(CompiledNode node, NodeExecutionContext context, int attempt);
}
