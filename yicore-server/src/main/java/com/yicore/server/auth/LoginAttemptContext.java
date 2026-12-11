/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

record LoginAttemptContext(
        String username,
        Optional<String> address,
        Optional<String> deviceId,
        Optional<String> sessionId) {

    LoginAttemptContext {
        address = Objects.requireNonNull(address, "address");
        deviceId = Objects.requireNonNull(deviceId, "deviceId");
        sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    static LoginAttemptContext from(
            String username,
            String address,
            String deviceId,
            String sessionId) {
        return new LoginAttemptContext(
                username,
                usableAddress(address),
                canonicalUuid(deviceId),
                canonicalUuid(sessionId));
    }

    private static Optional<String> usableAddress(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String value = raw.trim();
        return "<unknown>".equalsIgnoreCase(value)
                ? Optional.empty() : Optional.of(value);
    }

    private static Optional<String> canonicalUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String value = raw.trim();
        if (value.length() != 36) {
            return Optional.empty();
        }
        try {
            String canonical = UUID.fromString(value).toString();
            return canonical.equals(value.toLowerCase(Locale.ROOT))
                    ? Optional.of(canonical) : Optional.empty();
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }
}
