/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.Map;

public record ContextPatch(String branchNodeId, int branchIndex, Map<String, Object> writes) {
    public ContextPatch {
        if (branchNodeId == null || branchNodeId.isBlank()) {
            throw new IllegalArgumentException("Branch node ID must not be blank");
        }
        if (branchIndex < 0) {
            throw new IllegalArgumentException("Branch index must not be negative");
        }
        writes = PlainJsonValues.immutableMapCopy(writes);
    }
}
