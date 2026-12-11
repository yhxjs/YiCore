/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

public final class ContextMergeStrategyRegistry {
    private static final ContextMergeStrategyRegistry EMPTY =
            new ContextMergeStrategyRegistry(Map.<String, ContextMergeStrategy>of().entrySet());

    private final Map<String, ContextMergeStrategy> strategies;
    private final Set<String> names;

    private ContextMergeStrategyRegistry(
            Iterable<? extends Map.Entry<String, ContextMergeStrategy>> entries
    ) {
        Objects.requireNonNull(entries, "entries");
        Map<String, ContextMergeStrategy> collected = new TreeMap<>();
        for (Map.Entry<String, ContextMergeStrategy> entry : entries) {
            if (entry == null || entry.getKey() == null || entry.getKey().isBlank()) {
                throw new IllegalArgumentException("Context merge strategy name must not be blank");
            }
            ContextMergeStrategy strategy = entry.getValue();
            if (strategy == null) {
                throw new IllegalArgumentException("Context merge strategy must not be null");
            }
            if (collected.putIfAbsent(entry.getKey(), strategy) != null) {
                throw new IllegalArgumentException(
                        "Duplicate context merge strategy name '" + entry.getKey() + "'");
            }
        }
        this.strategies = Collections.unmodifiableMap(new LinkedHashMap<>(collected));
        this.names = Collections.unmodifiableSet(new LinkedHashSet<>(this.strategies.keySet()));
    }

    public static ContextMergeStrategyRegistry empty() {
        return EMPTY;
    }

    public static ContextMergeStrategyRegistry of(Map<String, ContextMergeStrategy> strategies) {
        Objects.requireNonNull(strategies, "strategies");
        return strategies.isEmpty() ? empty() : new ContextMergeStrategyRegistry(strategies.entrySet());
    }

    public static ContextMergeStrategyRegistry ofEntries(
            Iterable<? extends Map.Entry<String, ContextMergeStrategy>> entries
    ) {
        return new ContextMergeStrategyRegistry(entries);
    }

    public boolean contains(String name) {
        return name != null && strategies.containsKey(name);
    }

    public ContextMergeStrategy require(String name) {
        ContextMergeStrategy strategy = name == null ? null : strategies.get(name);
        if (strategy == null) {
            throw new IllegalArgumentException(
                    "Context merge strategy '" + Objects.toString(name, "") + "' is not registered");
        }
        return strategy;
    }

    public Set<String> names() {
        return names;
    }
}
