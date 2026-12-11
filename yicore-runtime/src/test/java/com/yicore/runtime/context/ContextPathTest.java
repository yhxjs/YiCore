/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContextPathTest {

    @Test
    void readsAndWritesNestedMapValues() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vars", new LinkedHashMap<>(Map.of("order", new LinkedHashMap<>(Map.of("id", 42)))));
        ContextPath path = ContextPath.parse("vars.order.id");

        assertEquals(42, path.get(root));
        assertTrue(path.contains(root));

        path.set(root, 84);

        assertEquals(84, path.get(root));
    }

    @Test
    void detectsEqualAncestorDescendantAndCanonicalListIndexOverlaps() {
        assertTrue(ContextPath.overlaps("vars.parent", "vars.parent"));
        assertTrue(ContextPath.overlaps("vars.parent", "vars.parent.child"));
        assertTrue(ContextPath.overlaps("vars.parent.child", "vars.parent"));
        assertTrue(ContextPath.overlaps("vars.items.0", "vars.items.0.name"));
        assertFalse(ContextPath.overlaps("vars.items.0", "vars.items.1"));
        assertFalse(ContextPath.overlaps("vars.parent", "vars.parental"));
    }

    @Test
    void createsMissingObjectsWhenWritingNestedValue() {
        Map<String, Object> root = new LinkedHashMap<>();

        ContextPath.parse("vars.order.id").set(root, 42);

        assertEquals(Map.of("vars", Map.of("order", Map.of("id", 42))), root);
    }

    @Test
    void distinguishesPresentNullFromMissingValue() {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("nullable", null);
        root.put("vars", vars);

        assertTrue(ContextPath.parse("vars.nullable").contains(root));
        assertFalse(ContextPath.parse("vars.missing").contains(root));
    }

    @Test
    void traversesExistingJsonArraysByIndex() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("items", List.of(new LinkedHashMap<>(Map.of("id", 7))));
        ContextPath path = ContextPath.parse("items.0.id");

        assertEquals(7, path.get(root));

        path.set(root, 8);
        assertEquals(8, path.get(root));
    }

    @Test
    void acceptsLiteralZeroArrayIndex() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("items", List.of("first"));

        ContextPath path = ContextPath.parse("items.0");

        assertTrue(path.contains(root));
        assertEquals("first", path.get(root));
    }

    @ParameterizedTest
    @ValueSource(strings = {"00", "01", "+1", "-1"})
    void rejectsNonCanonicalArrayIndexes(String index) {
        Map<String, Object> root = Map.of("items", List.of("first", "second"));

        assertThrows(
                IllegalArgumentException.class,
                () -> ContextPath.parse("items." + index).get(root)
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"٠١", "١", "०१", "१", "０１", "１", "١1", "1١"})
    void rejectsUnicodeAndMixedDecimalDigitsWhenTraversingArray(String index) {
        Map<String, Object> root = Map.of("items", List.of("first", "second"));
        ContextPath path = ContextPath.parse("items." + index);

        assertThrows(IllegalArgumentException.class, () -> path.get(root));
    }

    @Test
    void acceptsAsciiZeroAndOneArrayIndexes() {
        Map<String, Object> root = Map.of("items", List.of("first", "second"));

        assertEquals("first", ContextPath.parse("items.0").get(root));
        assertEquals("second", ContextPath.parse("items.1").get(root));
    }

    @Test
    void preservesNumericLookingMapKeys() {
        Map<String, Object> root = Map.of("items", Map.of(
                "01", "ascii",
                "٠١", "arabic",
                "१", "devanagari",
                "０１", "fullwidth"
        ));

        assertEquals("ascii", ContextPath.parse("items.01").get(root));
        assertEquals("arabic", ContextPath.parse("items.٠١").get(root));
        assertEquals("devanagari", ContextPath.parse("items.१").get(root));
        assertEquals("fullwidth", ContextPath.parse("items.０１").get(root));
    }

    @Test
    void rejectsTooLargeArrayIndexWithControlledIllegalArgumentException() {
        Map<String, Object> root = Map.of("items", List.of("first"));
        ContextPath path = ContextPath.parse("items.999999999999999999999999999999999999999999999999999999999999999999");

        assertThrowsExactly(IllegalArgumentException.class, () -> path.get(root));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", ".vars", "vars.", "vars..total", "vars. .total"})
    void rejectsMissingOrBlankPathSegments(String value) {
        assertThrows(IllegalArgumentException.class, () -> ContextPath.parse(value));
    }

    @Test
    void rejectsTraversalThroughScalarValue() {
        Map<String, Object> root = new LinkedHashMap<>(Map.of("vars", Map.of("total", 1)));

        assertThrows(
                IllegalArgumentException.class,
                () -> ContextPath.parse("vars.total.amount").set(root, 2)
        );
    }
}
