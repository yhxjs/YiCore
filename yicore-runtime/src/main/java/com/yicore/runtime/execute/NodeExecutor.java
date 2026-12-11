/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledNode;

@FunctionalInterface
public interface NodeExecutor {
    Object execute(CompiledNode node, NodeExecutionContext context);
}
