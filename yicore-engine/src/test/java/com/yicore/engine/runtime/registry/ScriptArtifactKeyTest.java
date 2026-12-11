/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScriptArtifactKeyTest {

    @Test
    void acceptsOnlyCanonicalPositiveDecimalVersions() {
        assertEquals(new ScriptArtifactKey("calc", "1"),
                new ScriptArtifactKey("calc", "1"));
        assertEquals(new ScriptArtifactKey("calc", "42"),
                new ScriptArtifactKey("calc", "42"));
    }

    @Test
    void rejectsNonCanonicalOrNonPositiveVersions() {
        for (String version : new String[]{"abc", "0", "-1", "05", "latest"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ScriptArtifactKey("calc", version), version);
        }
    }
}
