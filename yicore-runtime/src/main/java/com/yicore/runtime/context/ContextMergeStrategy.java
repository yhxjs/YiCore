/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import java.util.List;

@FunctionalInterface
public interface ContextMergeStrategy {
    Object merge(String path, List<BranchValue> values);
}
