/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.value;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlainJsonValuesTest {
    private static final int EXPECTED_MAX_NESTING_DEPTH = 128;
    private static final String CYCLE_MESSAGE = "Plain JSON value contains a cyclic container reference";
    private static final String DEPTH_MESSAGE =
            "Plain JSON value exceeds maximum nesting depth of " + EXPECTED_MAX_NESTING_DEPTH;

    @Test
    void rejectsEverySupportedContainerCycleWithControlledSanitizedErrors() {
        List<Object> selfList = new ArrayList<>();
        selfList.add(selfList);

        Map<String, Object> selfMap = new LinkedHashMap<>();
        selfMap.put("self", selfMap);

        Map<String, Object> mutualMap = new LinkedHashMap<>();
        List<Object> mutualList = new ArrayList<>();
        mutualMap.put("list", mutualList);
        mutualList.add(mutualMap);

        Object[] selfArray = new Object[1];
        selfArray[0] = selfArray;

        assertControlledRejection(selfList, CYCLE_MESSAGE);
        assertControlledRejection(selfMap, CYCLE_MESSAGE);
        assertControlledRejection(mutualMap, CYCLE_MESSAGE);
        assertControlledRejection(selfArray, CYCLE_MESSAGE);
    }

    @Test
    void acceptsSharedAcyclicAliasesAsOwnedImmutableValues() {
        Map<String, Object> shared = new LinkedHashMap<>();
        shared.put("name", "original");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("left", shared);
        source.put("right", shared);

        Map<String, Object> copy = PlainJsonValues.immutableMapCopy(source);
        shared.put("name", "changed");

        assertEquals(Map.of("name", "original"), copy.get("left"));
        assertEquals(Map.of("name", "original"), copy.get("right"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) copy.get("left")).put("extra", true));
    }

    @Test
    void acceptsMaximumNestingDepthAndRejectsNextLevel() {
        Object atBoundary = nestedMaps(EXPECTED_MAX_NESTING_DEPTH);
        Object beyondBoundary = nestedMaps(EXPECTED_MAX_NESTING_DEPTH + 1);

        PlainJsonValues.immutableCopy(atBoundary);
        assertControlledRejection(beyondBoundary, DEPTH_MESSAGE);
    }

    @Test
    void safelyNormalizesPrimitiveArraysAndCycleChecksObjectArrays() {
        assertEquals(List.of(1, 2, 3), PlainJsonValues.immutableCopy(new int[]{1, 2, 3}));

        Object[] selfArray = new Object[1];
        selfArray[0] = selfArray;
        assertControlledRejection(selfArray, CYCLE_MESSAGE);
    }

    private static Object nestedMaps(int depth) {
        Object value = "leaf";
        for (int level = 0; level < depth; level++) {
            value = Map.of("child", value);
        }
        return value;
    }

    private static void assertControlledRejection(Object value, String expectedMessage) {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> PlainJsonValues.immutableCopy(value)
        );
        assertEquals(expectedMessage, exception.getMessage());
        assertFalse(exception.getMessage().contains("java."));
        assertFalse(exception.getMessage().contains("StackOverflowError"));
        assertFalse(exception.getMessage().contains("PlainJsonValues"));
        assertFalse(exception.getMessage().contains("\n"));
    }
}
