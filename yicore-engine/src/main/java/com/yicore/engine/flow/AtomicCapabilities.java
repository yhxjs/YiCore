/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import java.util.Set;

/** Compiler implementation nodes are not public atomic capabilities. */
public final class AtomicCapabilities {
    private AtomicCapabilities() { }
    public static final Set<String> INTERNAL = Set.of("fieldMap", "flowOutput", "listProcess", "flowLoopResult", "flowLoopGuard", "dataOperation", "decisionTable");
}
