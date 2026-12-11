/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record AsyncExecutionEnvelope(
        String chainName,
        Map<String, Object> params,
        String rawIdempotencyKey,
        String storageIdempotencyKey,
        String callbackPath,
        String consumerCode,
        InteractionCryptoSuite cryptoSuite,
        String ownKeyFingerprint,
        Instant authenticatedAt,
        String pinnedVersion,
        String pinnedHash, long tenantId, String environmentCode) {

    public AsyncExecutionEnvelope(String chainName, Map<String, Object> params, String rawIdempotencyKey,
            String storageIdempotencyKey, String callbackPath, String consumerCode, InteractionCryptoSuite cryptoSuite,
            String ownKeyFingerprint, Instant authenticatedAt, String pinnedVersion, String pinnedHash, long tenantId) {
        this(chainName, params, rawIdempotencyKey, storageIdempotencyKey, callbackPath, consumerCode, cryptoSuite,
                ownKeyFingerprint, authenticatedAt, pinnedVersion, pinnedHash, tenantId, "production");
    }

    public AsyncExecutionEnvelope {
        if (tenantId <= 0) throw new IllegalArgumentException("tenantId must be positive");
        if (environmentCode == null || !environmentCode.matches("[a-z][a-z0-9_-]{0,31}"))
            throw new IllegalArgumentException("environmentCode is invalid");
        chainName = requireText(chainName, "chainName");
        callbackPath = requireText(callbackPath, "callbackPath");
        consumerCode = requireText(consumerCode, "consumerCode");
        cryptoSuite = Objects.requireNonNull(cryptoSuite, "cryptoSuite");
        authenticatedAt = Objects.requireNonNull(authenticatedAt, "authenticatedAt");
        params = params == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " cannot be blank");
        }
        return value;
    }
}
