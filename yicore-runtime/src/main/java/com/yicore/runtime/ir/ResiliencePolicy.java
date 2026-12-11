/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

public record ResiliencePolicy(
        long timeoutMs,
        int maxRetries,
        long retryIntervalMs
) {
}
