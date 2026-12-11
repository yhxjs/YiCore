/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/** Immutable revisioned registry wake-up event. */
public record RegistrySyncEvent(
        RegistryResourceType resourceType,
        RegistrySyncAction action,
        String resourceCode,
        String version,
        String hash,
        long governanceRevision,
        String sourceInstanceId,
        Instant timestamp) implements Serializable {

    private static final long serialVersionUID = 1L;

    public RegistrySyncEvent {
        resourceType = Objects.requireNonNull(resourceType, "resourceType");
        action = Objects.requireNonNull(action, "action");
        resourceCode = required(resourceCode, "resourceCode");
        if (governanceRevision < 0) {
            throw new IllegalArgumentException("governanceRevision must not be negative");
        }
        timestamp = timestamp == null ? Instant.now() : timestamp;
    }

    public RegistrySyncEvent withSourceInstanceId(String source) {
        return new RegistrySyncEvent(resourceType, action, resourceCode, version, hash,
                governanceRevision, source, timestamp);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
