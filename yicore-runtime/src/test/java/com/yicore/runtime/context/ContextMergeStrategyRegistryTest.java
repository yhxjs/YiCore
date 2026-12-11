/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import org.junit.jupiter.api.Test;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContextMergeStrategyRegistryTest {

    private static final ContextMergeStrategy FIRST = (path, values) -> values.getFirst().value();
    private static final ContextMergeStrategy LAST = (path, values) -> values.getLast().value();

    @Test
    void emptyRegistryHasNoNamesAndRejectsMissingStrategies() {
        ContextMergeStrategyRegistry registry = ContextMergeStrategyRegistry.empty();

        assertTrue(registry.names().isEmpty());
        assertFalse(registry.contains("missing"));
        assertFalse(registry.contains(null));
        assertThrows(IllegalArgumentException.class, () -> registry.require("missing"));
        assertThrows(IllegalArgumentException.class, () -> registry.require(null));
    }

    @Test
    void exposesOneImmutableSnapshotThroughNamesContainsAndRequire() {
        Map<String, ContextMergeStrategy> source = new LinkedHashMap<>();
        source.put("zeta", LAST);
        source.put("alpha", FIRST);
        ContextMergeStrategyRegistry registry = ContextMergeStrategyRegistry.of(source);
        source.clear();

        assertEquals(List.of("alpha", "zeta"), List.copyOf(registry.names()));
        assertTrue(registry.contains("alpha"));
        assertSame(FIRST, registry.require("alpha"));
        assertThrows(UnsupportedOperationException.class, () -> registry.names().remove("alpha"));
    }

    @Test
    void nameOrderingDoesNotDependOnRegistrationOrder() {
        ContextMergeStrategyRegistry first = ContextMergeStrategyRegistry.of(
                new LinkedHashMap<>(Map.of("zeta", LAST, "alpha", FIRST)));
        LinkedHashMap<String, ContextMergeStrategy> reverse = new LinkedHashMap<>();
        reverse.put("alpha", FIRST);
        reverse.put("zeta", LAST);
        ContextMergeStrategyRegistry second = ContextMergeStrategyRegistry.of(reverse);

        assertEquals(List.copyOf(first.names()), List.copyOf(second.names()));
        assertEquals(List.of("alpha", "zeta"), List.copyOf(first.names()));
    }

    @Test
    void rejectsBlankDuplicateAndNullRegistrations() {
        assertThrows(IllegalArgumentException.class, () -> ContextMergeStrategyRegistry.ofEntries(List.of(
                Map.entry(" ", FIRST))));
        assertThrows(IllegalArgumentException.class, () -> ContextMergeStrategyRegistry.ofEntries(List.of(
                Map.entry("same", FIRST), Map.entry("same", LAST))));
        List<Map.Entry<String, ContextMergeStrategy>> nullEntry = new ArrayList<>();
        nullEntry.add(null);
        assertThrows(IllegalArgumentException.class, () -> ContextMergeStrategyRegistry.ofEntries(nullEntry));
        List<Map.Entry<String, ContextMergeStrategy>> nullName = new ArrayList<>();
        nullName.add(new AbstractMap.SimpleImmutableEntry<>(null, FIRST));
        assertThrows(IllegalArgumentException.class, () -> ContextMergeStrategyRegistry.ofEntries(nullName));
        List<Map.Entry<String, ContextMergeStrategy>> nullStrategy = new ArrayList<>();
        nullStrategy.add(new AbstractMap.SimpleImmutableEntry<>("missing", null));
        assertThrows(IllegalArgumentException.class, () -> ContextMergeStrategyRegistry.ofEntries(nullStrategy));
    }
}
