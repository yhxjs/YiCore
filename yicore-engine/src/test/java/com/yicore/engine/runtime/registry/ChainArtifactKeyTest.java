/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChainArtifactKeyTest {

    @Test
    void acceptsOnlyCanonicalPositiveDecimalVersions() {
        assertEquals(new ChainArtifactKey("orders", "1"),
                new ChainArtifactKey("orders", "1"));
        assertEquals(new ChainArtifactKey("orders", "42"),
                new ChainArtifactKey("orders", "42"));
    }

    @Test
    void rejectsNonCanonicalOrNonPositiveVersions() {
        for (String version : new String[]{"abc", "0", "-1", "05", "latest"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ChainArtifactKey("orders", version), version);
        }
    }
}
