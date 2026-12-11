/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.source;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ResolvedScriptTest {
    @Test
    void snapshotIsAStableValue() {
        ResolvedScript script = new ResolvedScript("tax", "v1", "groovy", "return 42");

        assertEquals("tax", script.scriptCode());
        assertEquals("v1", script.version());
        assertEquals("groovy", script.language());
        assertEquals("return 42", script.script());
        assertEquals(new ResolvedScript("tax", "v1", "groovy", "return 42"), script);
    }

    @Test
    void snapshotRejectsNullOrBlankValues() {
        assertThrows(IllegalArgumentException.class,
                () -> new ResolvedScript(" ", "v1", "groovy", "return 42"));
        assertThrows(IllegalArgumentException.class,
                () -> new ResolvedScript("tax", " ", "groovy", "return 42"));
        assertThrows(IllegalArgumentException.class,
                () -> new ResolvedScript("tax", "v1", " ", "return 42"));
        assertThrows(IllegalArgumentException.class,
                () -> new ResolvedScript("tax", "v1", "groovy", " "));
        assertThrows(IllegalArgumentException.class,
                () -> new ResolvedScript(null, "v1", "groovy", "return 42"));
    }

    @Test
    void resolverExposesOnlySnapshotLookup() throws Exception {
        Method[] methods = ScriptSourceResolver.class.getDeclaredMethods();
        Method find = ScriptSourceResolver.class.getMethod("find", String.class, String.class);

        assertEquals(1, methods.length);
        assertEquals(Optional.class, find.getReturnType());
    }
}
