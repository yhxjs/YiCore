/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.variable;

import com.yicore.engine.runtime.normalize.VarAssignConfig;
import com.yicore.engine.runtime.support.ExecutionControl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VarAssignProcessorTest {

    private final VarAssignProcessor processor = new VarAssignProcessor();

    @Test
    void missingAndExplicitNullAreNull() {
        assertNull(processor.execute(new VarAssignConfig(null), control()));
    }

    @Test
    void configOwnsImmutableJsonAndRejectsNonJsonValues() {
        var source = new java.util.ArrayList<>(List.of("hello"));
        var config = new VarAssignConfig(source);
        source.add("later");
        assertEquals(List.of("hello"), processor.execute(config, control()));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) config.value()).clear());
        assertThrows(IllegalArgumentException.class, () -> new VarAssignConfig(new Object()));
    }

    @Test
    void preservesLiteralJsonWithoutReadingVariables() {
        Object result = processor.execute(
                new VarAssignConfig(Map.of("items", List.of("${id}", "id=${id}"))),
                control());

        assertEquals(Map.of("items", List.of("${id}", "id=${id}")), result);
    }

    private static ExecutionControl control() {
        return new ExecutionControl() {
            @Override
            public void checkpoint() {
            }

            @Override
            public long remainingMillis() {
                return Long.MAX_VALUE;
            }
        };
    }
}
