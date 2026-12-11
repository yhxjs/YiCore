/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory applied revision ledger. Resource type is part of the key so a
 * chain and a script with the same code never suppress one another.
 */
public final class AppliedGovernanceRevisionStore {
    private final Map<Key, Long> applied = new ConcurrentHashMap<>();

    /** Atomically accepts only a strictly newer revision. */
    public boolean markIfNewer(RegistryResourceType resourceType,
                               String resourceCode,
                               long revision) {
        Key key = new Key(resourceType, resourceCode);
        if (revision < 0) {
            return false;
        }
        final boolean[] accepted = {false};
        applied.compute(key, (ignored, current) -> {
            if (current == null || revision > current) {
                accepted[0] = true;
                return revision;
            }
            return current;
        });
        return accepted[0];
    }

    public long appliedRevision(RegistryResourceType resourceType, String resourceCode) {
        return applied.getOrDefault(new Key(resourceType, resourceCode), 0L);
    }

    public void markApplied(RegistryResourceType resourceType, String resourceCode, long revision) {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must not be negative");
        }
        applied.put(new Key(resourceType, resourceCode), revision);
    }

    /** Restores a failed attempt only when no newer revision has replaced it. */
    public void restoreIfCurrent(RegistryResourceType resourceType, String resourceCode,
                                 long failedRevision, long previous) {
        Key key = new Key(resourceType, resourceCode);
        applied.compute(key, (ignored, current) -> {
            if (current == null || current.longValue() != failedRevision) {
                return current;
            }
            return previous <= 0L ? null : previous;
        });
    }

    public void clear() {
        applied.clear();
    }

    private record Key(RegistryResourceType resourceType, String resourceCode) {
        private Key {
            resourceType = Objects.requireNonNull(resourceType, "resourceType");
            if (resourceCode == null || resourceCode.isBlank()) {
                throw new IllegalArgumentException("resourceCode must not be blank");
            }
            resourceCode = resourceCode.trim();
        }
    }
}
