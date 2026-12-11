/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProtocolJsonValuesTest {
    @Test
    @SuppressWarnings("unchecked")
    void returnsOwnedImmutableCopiesThatPreserveJsonNull() {
        List<Object> nested = new ArrayList<>(Arrays.asList("first", null));
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("nested", nested);
        source.put("nothing", null);

        Map<String, Object> copy = ProtocolJsonValues.immutableMapCopy(source);
        nested.set(0, "changed");
        source.put("added", true);

        assertEquals("first", ((List<Object>) copy.get("nested")).get(0));
        assertNull(((List<Object>) copy.get("nested")).get(1));
        assertNull(copy.get("nothing"));
        assertThrows(UnsupportedOperationException.class, () -> copy.put("other", 1));
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) copy.get("nested")).add("other"));
    }

    @Test
    void acceptsOnlyPlainJsonScalarsMapsAndLists() {
        assertNull(ProtocolJsonValues.immutableCopy(null));
        assertEquals(List.of("text", true, 1, 2L, 3.5),
                ProtocolJsonValues.immutableCopy(List.of("text", true, 1, 2L, 3.5)));
        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(new Object()));
        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(new int[]{1, 2}));
    }

    @Test
    void rejectsNonStringMapKeys() {
        Map<Object, Object> source = new LinkedHashMap<>();
        source.put(1, "value");

        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(source));
    }

    @Test
    void rejectsDirectAndMutualContainerCycles() {
        List<Object> direct = new ArrayList<>();
        direct.add(direct);
        Map<String, Object> mutualMap = new LinkedHashMap<>();
        List<Object> mutualList = new ArrayList<>();
        mutualMap.put("list", mutualList);
        mutualList.add(mutualMap);

        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(direct));
        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(mutualMap));
    }

    @Test
    void acceptsDepth128AndRejectsDepth129() {
        ProtocolJsonValues.immutableCopy(nestedMaps(128));

        assertThrows(IllegalArgumentException.class,
                () -> ProtocolJsonValues.immutableCopy(nestedMaps(129)));
    }

    private static Object nestedMaps(int depth) {
        Object value = "leaf";
        for (int level = 0; level < depth; level++) {
            value = Map.of("child", value);
        }
        return value;
    }
}
