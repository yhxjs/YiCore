/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;

interface NodeCompileHandler {
    NodeType type();

    CompiledNode compile(NodeDefinition source, NodeCompileContext context);
}

