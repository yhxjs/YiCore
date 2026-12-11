/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

public interface CancellationToken {
    boolean isCancelled();

    String reason();

    void throwIfCancelled(String nodeId);
}
