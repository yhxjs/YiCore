/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultExecutionContextTest {

    @Test
    void enforcesBuiltInNamespacePermissions() {
        DefaultExecutionContext context = context();

        assertEquals(42, context.get("input.order.id"));
        assertEquals("exec-1", context.get("meta.executionId"));
        assertThrows(IllegalArgumentException.class, () -> context.set("input.order.id", 43));
        assertThrows(IllegalArgumentException.class, () -> context.set("meta.executionId", "exec-2"));

        context.set("vars.total", 10);
        context.set("output.result", "accepted");

        assertEquals(10, context.get("vars.total", Integer.class));
        assertEquals("accepted", context.output().get("result"));
    }

    @Test
    void rejectsWritesOutsideWritableNamespaces() {
        DefaultExecutionContext context = context();

        assertThrows(IllegalArgumentException.class, () -> context.set("unknown.value", 1));
        assertThrows(IllegalArgumentException.class, () -> context.set("loop.index", 1));
        assertThrows(IllegalArgumentException.class, () -> context.set("error.code", "failed"));
    }

    @Test
    void pushesAndRemovesReadOnlyLoopAndErrorScopes() throws Exception {
        DefaultExecutionContext context = context();

        try (AutoCloseable loop = context.pushScope("loop", Map.of("index", 2, "item", "book"), true)) {
            assertEquals(2, context.get("loop.index"));
            assertEquals("book", context.get("loop.item"));
            assertThrows(IllegalArgumentException.class, () -> context.set("loop.index", 3));

            try (AutoCloseable error = context.pushScope("error", Map.of("code", "YC-FAILED"), true)) {
                assertEquals("YC-FAILED", context.get("error.code"));
            }
            assertFalse(context.contains("error.code"));
        }

        assertFalse(context.contains("loop.index"));
    }

    @Test
    void restoresOuterScopeWhenNestedScopeCloses() throws Exception {
        DefaultExecutionContext context = context();

        try (AutoCloseable outer = context.pushScope("loop", Map.of("index", 1), true)) {
            try (AutoCloseable inner = context.pushScope("loop", Map.of("index", 2), true)) {
                assertEquals(2, context.get("loop.index"));
            }
            assertEquals(1, context.get("loop.index"));
        }
    }

    @Test
    void scopeCloseIsIdempotentAndDoesNotRemoveReplacementScope() throws Exception {
        DefaultExecutionContext context = context();
        AutoCloseable first = context.pushScope("loop", Map.of("index", 1), true);
        AutoCloseable second = context.pushScope("loop", Map.of("index", 2), true);

        first.close();
        assertEquals(2, context.get("loop.index"));

        second.close();
        second.close();
        assertFalse(context.contains("loop.index"));
    }

    @Test
    void closesIdenticalMutableScopesByIdentityOutOfOrder() throws Exception {
        DefaultExecutionContext context = context();
        AutoCloseable outer = context.pushScope("node", Map.of("x", 1), false);
        AutoCloseable inner = context.pushScope("node", Map.of("x", 1), false);

        outer.close();
        assertEquals(1, context.get("node.x"));

        context.set("node.x", 2);
        assertEquals(2, context.get("node.x"));

        inner.close();
        assertFalse(context.contains("node.x"));
    }

    @Test
    void closesIdenticalReadOnlyScopesByIdentityOutOfOrder() throws Exception {
        DefaultExecutionContext context = context();
        AutoCloseable outer = context.pushScope("loop", Map.of("index", 1), true);
        AutoCloseable inner = context.pushScope("loop", Map.of("index", 1), true);

        outer.close();
        assertEquals(1, context.get("loop.index"));
        assertThrows(IllegalArgumentException.class, () -> context.set("loop.index", 2));

        inner.close();
        assertFalse(context.contains("loop.index"));
    }

    @Test
    void snapshotAndReturnedValuesDoNotAliasMutableContextData() {
        Map<String, Object> nestedOrder = new LinkedHashMap<>();
        List<Object> lines = new ArrayList<>();
        lines.add(new LinkedHashMap<>(Map.of("sku", "A")));
        nestedOrder.put("id", 42);
        nestedOrder.put("lines", lines);
        Map<String, Object> input = new LinkedHashMap<>(Map.of("order", nestedOrder));
        DefaultExecutionContext context = new DefaultExecutionContext(
                input,
                Map.of("settings", Map.of("tax", 1)),
                Map.of("executionId", "exec-1")
        );

        ContextSnapshot snapshot = context.snapshot();
        nestedOrder.put("id", 99);
        lines.add(Map.of("sku", "B"));
        context.set("vars.settings.tax", 2);
        @SuppressWarnings("unchecked")
        Map<String, Object> readOrder = (Map<String, Object>) context.get("input.order");
        assertThrows(UnsupportedOperationException.class, () -> readOrder.put("id", 100));
        @SuppressWarnings("unchecked")
        Map<String, Object> snapSettings = (Map<String, Object>) snapshot.get("vars.settings");

        assertEquals(42, context.get("input.order.id"));
        assertFalse(context.contains("input.order.lines.1"));
        assertEquals(1, snapSettings.get("tax"));
        assertNotSame(context.get("vars.settings"), snapSettings);
    }

    @Test
    void outputReturnsDeepIsolatedReadOnlyView() {
        DefaultExecutionContext context = context();
        context.set("output.payload", Map.of("items", List.of(new LinkedHashMap<>(Map.of("id", 1)))));

        Map<String, Object> output = context.output();
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) output.get("payload");
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) payload.get("items");

        assertThrows(UnsupportedOperationException.class, () -> output.put("other", 2));
        assertThrows(UnsupportedOperationException.class, () -> items.add(Map.of("id", 2)));
        assertEquals(1, context.get("output.payload.items.0.id"));
    }

    @Test
    void branchStartsFromSnapshotAndTracksOnlyBranchWrites() {
        DefaultExecutionContext parent = context();
        parent.set("vars.total", 1);
        ContextSnapshot snapshot = parent.snapshot();
        parent.set("vars.total", 9);
        DefaultExecutionContext branch = DefaultExecutionContext.branch(snapshot, "branch-b", 1);

        assertEquals(1, branch.get("vars.total"));
        branch.set("vars.total", 3);
        branch.set("output.result", new LinkedHashMap<>(Map.of("status", "ok")));
        branch.pushScope("loop", Map.of("index", 4), true);
        ContextPatch patch = branch.patch();

        assertEquals("branch-b", patch.branchNodeId());
        assertEquals(1, patch.branchIndex());
        assertEquals(Map.of(
                "vars.total", 3,
                "output.result", Map.of("status", "ok")
        ), patch.writes());
        assertFalse(patch.writes().containsKey("loop.index"));
        assertEquals(9, parent.get("vars.total"));
    }

    @Test
    void branchPatchDoesNotAliasValuesPassedToSetOrReturnedByPatch() {
        DefaultExecutionContext branch = DefaultExecutionContext.branch(context().snapshot(), "branch-a", 0);
        List<Object> values = new ArrayList<>(List.of(new LinkedHashMap<>(Map.of("id", 1))));

        branch.set("vars.items", values);
        ContextPatch patch = branch.patch();
        values.add(Map.of("id", 2));
        @SuppressWarnings("unchecked")
        List<Object> patchValues = (List<Object>) patch.writes().get("vars.items");

        assertEquals(1, patchValues.size());
        assertThrows(UnsupportedOperationException.class, () -> patchValues.add(Map.of("id", 3)));
        assertEquals(1, ((List<?>) branch.get("vars.items")).size());
    }

    @Test
    void writesMutableScopeWithoutCapturingBranchPatchAndRestoresAfterClose() throws Exception {
        DefaultExecutionContext branch = DefaultExecutionContext.branch(context().snapshot(), "branch-a", 0);

        try (AutoCloseable outer = branch.pushScope("node", Map.of("x", 1), false)) {
            branch.set("node.x", 2);
            try (AutoCloseable inner = branch.pushScope("node", Map.of("x", 10), false)) {
                branch.set("node.x", 11);
                assertEquals(11, branch.get("node.x"));
            }

            assertEquals(2, branch.get("node.x"));
            assertFalse(branch.patch().writes().containsKey("node.x"));
        }

        assertFalse(branch.contains("node.x"));
    }

    @Test
    void rejectsCyclicAndOverDeepContainersWithoutStackOverflow() {
        List<Object> selfList = new ArrayList<>();
        selfList.add(selfList);
        Map<String, Object> selfMap = new LinkedHashMap<>();
        selfMap.put("self", selfMap);
        Object[] selfArray = new Object[1];
        selfArray[0] = selfArray;
        Object overDeep = "leaf";
        for (int level = 0; level <= com.yicore.runtime.value.PlainJsonValues.MAX_NESTING_DEPTH; level++) {
            overDeep = Map.of("child", overDeep);
        }

        DefaultExecutionContext context = context();
        for (Object value : List.of(selfList, selfMap, selfArray, overDeep)) {
            assertThrows(IllegalArgumentException.class, () -> context.set("vars.value", value));
            assertThrows(IllegalArgumentException.class, () -> new DefaultExecutionContext(
                    Map.of("value", value), Map.of(), Map.of()));
            assertThrows(IllegalArgumentException.class, () -> context.pushScope(
                    "node", Map.of("value", value), false));
        }
    }

    @Test
    void normalizesPlainJsonArraysAtEveryContextBoundary() throws Exception {
        DefaultExecutionContext context = new DefaultExecutionContext(
                Map.of("values", new int[]{1, 2}), Map.of(), Map.of());

        context.set("vars.values", new String[]{"a", "b"});
        try (AutoCloseable ignored = context.pushScope("node", Map.of("values", new boolean[]{true}), false)) {
            assertEquals(List.of(true), context.get("node.values"));
        }

        assertEquals(List.of(1, 2), context.get("input.values"));
        assertEquals(List.of("a", "b"), context.get("vars.values"));
        assertEquals(List.of("a", "b"), context.snapshot().get("vars.values"));
    }

    @ParameterizedTest
    @MethodSource("nonJsonValues")
    void rejectsNonJsonValuesAtContextInputBoundaries(Object value) {
        assertThrows(IllegalArgumentException.class, () -> new DefaultExecutionContext(
                Map.of("value", value), Map.of(), Map.of()
        ));
        assertThrows(IllegalArgumentException.class, () -> context().set("vars.value", value));
        DefaultExecutionContext scopedContext = context();
        assertThrows(IllegalArgumentException.class, () -> scopedContext.pushScope(
                "node", Map.of("value", value), false
        ));
    }

    @ParameterizedTest
    @MethodSource("nonFiniteNumbers")
    void rejectsNonFiniteNumbersAtContextInputBoundaries(Number value) {
        assertThrows(IllegalArgumentException.class, () -> new DefaultExecutionContext(
                Map.of("value", value), Map.of(), Map.of()
        ));
        assertThrows(IllegalArgumentException.class, () -> context().set("vars.value", value));
    }

    private static Stream<Number> nonFiniteNumbers() {
        return Stream.of(
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY
        );
    }

    private static Stream<Object> nonJsonValues() {
        return Stream.of(
                Instant.parse("2026-07-28T00:00:00Z"),
                LocalDate.of(2026, 7, 28),
                LocalDateTime.of(2026, 7, 28, 0, 0),
                OffsetDateTime.of(2026, 7, 28, 0, 0, 0, 0, ZoneOffset.UTC),
                ZonedDateTime.of(2026, 7, 28, 0, 0, 0, 0, ZoneOffset.UTC),
                UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
        );
    }

    private static DefaultExecutionContext context() {
        return new DefaultExecutionContext(
                Map.of("order", Map.of("id", 42)),
                Map.of(),
                Map.of("executionId", "exec-1")
        );
    }
}
