/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import java.time.Instant;

public record ScriptValidationReceipt(int versionNo, String sourceHash,
                                      boolean success, String errorCode,
                                      String message, Instant validatedAt) {
    public ScriptValidationReceipt {
        if (versionNo <= 0 || sourceHash == null || sourceHash.isBlank()) {
            throw new IllegalArgumentException("versionNo and sourceHash are required");
        }
        validatedAt = validatedAt == null ? Instant.now() : validatedAt;
    }
}
