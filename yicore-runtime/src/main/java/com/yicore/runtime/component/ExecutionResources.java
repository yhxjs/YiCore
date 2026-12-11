/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Opaque invocation-local snapshots, shared by branches and nested components but never exported as data. */
public final class ExecutionResources {
    public interface RevisionedResource { ResourceRevision resourceRevision(); }
    public record ResourceRevision(String kind, long id, long revision) {
        public ResourceRevision {
            if (kind == null || !kind.matches("[A-Z_]{1,32}") || id <= 0 || revision <= 0) throw new IllegalArgumentException("Invalid resource revision");
        }
    }
    private final Map<Key, Object> values = new HashMap<>();
    private final String environmentCode;

    public ExecutionResources() { this("production"); }

    public ExecutionResources(String environmentCode) {
        this.environmentCode = Objects.requireNonNull(environmentCode, "environmentCode");
    }

    public String environmentCode() { return environmentCode; }
    public synchronized <T> T snapshot(Class<T> type, String id, Supplier<T> supplier) {
        var key = new Key(Objects.requireNonNull(type), Objects.requireNonNull(id));
        Object value = values.get(key);
        if (value == null) {
            if (values.size() >= 256) throw new IllegalStateException("Execution resource snapshot limit exceeded");
            value = Objects.requireNonNull(supplier.get(), "resource snapshot"); values.put(key, value);
        }
        return type.cast(value);
    }
    /** Only numeric identities and versions enter internal traces; snapshot payloads stay opaque. */
    public synchronized java.util.List<Map<String, Object>> revisions() {
        return values.values().stream().filter(RevisionedResource.class::isInstance).map(RevisionedResource.class::cast)
                .map(RevisionedResource::resourceRevision).distinct().sorted(java.util.Comparator.comparing(ResourceRevision::kind).thenComparingLong(ResourceRevision::id))
                .map(r -> Map.<String, Object>of("kind", r.kind(), "id", Long.toString(r.id()), "revision", r.revision())).toList();
    }
    private record Key(Class<?> type, String id) { }
}
