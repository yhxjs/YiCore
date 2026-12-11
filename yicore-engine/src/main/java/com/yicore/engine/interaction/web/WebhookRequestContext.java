/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;

import java.time.Instant;
import java.util.Objects;

public record WebhookRequestContext(
        String consumerCode,
        InteractionCryptoSuite cryptoSuite,
        String ownKeyFingerprint,
        Instant authenticatedAt, long tenantId, String environmentCode) {

    public WebhookRequestContext(String consumerCode, InteractionCryptoSuite cryptoSuite,
            String ownKeyFingerprint, Instant authenticatedAt, long tenantId) {
        this(consumerCode, cryptoSuite, ownKeyFingerprint, authenticatedAt, tenantId, "production");
    }

    public WebhookRequestContext {
        if (consumerCode == null || consumerCode.isBlank()) {
            throw new IllegalArgumentException("consumerCode cannot be blank");
        }
        if (tenantId <= 0) throw new IllegalArgumentException("tenantId must be positive");
        Objects.requireNonNull(cryptoSuite, "cryptoSuite");
        Objects.requireNonNull(authenticatedAt, "authenticatedAt");
        if (environmentCode == null || !environmentCode.matches("[a-z][a-z0-9_-]{0,31}"))
            throw new IllegalArgumentException("environmentCode is invalid");
    }
}
