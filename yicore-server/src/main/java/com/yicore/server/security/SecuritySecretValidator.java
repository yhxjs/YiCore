/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import java.util.Set;

public final class SecuritySecretValidator {
    private static final int MINIMUM_LENGTH = 32;
    private static final Set<String> PUBLISHED_PLACEHOLDERS = Set.of(
            "change-me-use-long-secret-hs256-key!!",
            "replace-with-a-long-random-bootstrap-token");

    private SecuritySecretValidator() {
    }

    /**
     * 低熵阈值：长度达标但字符多样性极差的密钥（如同一字符重复 32 次）
     * 无法抵御离线猜测，直接拒绝启动。
     */
    private static final int MINIMUM_UNIQUE_CHARACTERS = 16;

    public static String requireStrong(String property, String secret) {
        String candidate = secret == null ? "" : secret.trim();
        if (candidate.length() < MINIMUM_LENGTH
                || PUBLISHED_PLACEHOLDERS.contains(candidate)) {
            throw new IllegalStateException(property
                    + " must be at least 32 characters and must not use a published placeholder");
        }
        // A random 32-byte hex secret need not contain all 16 hex digits.
        boolean fullLengthHex = candidate.matches("[0-9a-fA-F]{64}");
        boolean repeatedHex = false;
        if (fullLengthHex) {
            for (int blockSize = 1; blockSize <= 16; blockSize *= 2) {
                if (candidate.equals(candidate.substring(0, blockSize).repeat(64 / blockSize))) {
                    repeatedHex = true;
                    break;
                }
            }
        }
        int minimumUnique = fullLengthHex ? 8 : MINIMUM_UNIQUE_CHARACTERS;
        if (repeatedHex || candidate.chars().distinct().count() < minimumUnique) {
            throw new IllegalStateException(property
                    + " looks like a low-entropy secret; generate it with a CSPRNG"
                    + " (for example: openssl rand -hex 32)");
        }
        return secret;
    }
}
