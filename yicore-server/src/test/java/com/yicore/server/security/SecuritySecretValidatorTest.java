/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SecuritySecretValidatorTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "0189b26d1a0739ce2234182edc713954addb2039ea192609ae3d132526a6d905",
            "0189B26D1A0739CE2234182EDC713954ADDB2039EA192609AE3D132526A6D905"
    })
    void acceptsFullLengthHexSecretsWithoutRequiringEveryHexDigit(String secret) {
        assertEquals(secret, SecuritySecretValidator.requireStrong("test.secret", secret));
    }

    @Test
    void rejectsLowDiversityAndPublishedSecrets() {
        for (String secret : new String[]{"a".repeat(64), "abcd".repeat(16),
                "abcdefgh".repeat(8), "01234567".repeat(8), "abcdef01".repeat(8),
                "0123456789abcdef".repeat(4), "change-me-use-long-secret-hs256-key!!",
                "replace-with-a-long-random-bootstrap-token"}) {
            assertThrows(IllegalStateException.class,
                    () -> SecuritySecretValidator.requireStrong("test.secret", secret));
        }
    }
}
