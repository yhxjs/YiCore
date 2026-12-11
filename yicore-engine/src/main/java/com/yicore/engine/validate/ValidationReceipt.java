/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

import java.time.Instant;
import java.util.List;

/**
 * Immutable, hash-bound result of one platform validation attempt.
 */
public record ValidationReceipt(
        int versionNo,
        String compiledHash,
        boolean success,
        List<ValidateIssue> issues,
        Instant validatedAt
) {
    public ValidationReceipt {
        if (versionNo <= 0) {
            throw new IllegalArgumentException("versionNo must be positive");
        }
        if (compiledHash == null || compiledHash.isBlank()) {
            throw new IllegalArgumentException("compiledHash must not be blank");
        }
        issues = issues == null ? List.of() : List.copyOf(issues);
        validatedAt = validatedAt == null ? Instant.now() : validatedAt;
    }
}
