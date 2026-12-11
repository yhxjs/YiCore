/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.cache;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MemoryCacheOpsTest {

    @Test
    void publish_delivers() {
        MemoryCacheOps ops = new MemoryCacheOps();
        AtomicReference<String> got = new AtomicReference<>();
        ops.subscribe("ch", String.class, got::set);
        ops.publish("ch", "hi");
        assertEquals("hi", got.get());
    }

    @Test
    void publish_toUnknownChannel_noError() {
        MemoryCacheOps ops = new MemoryCacheOps();
        assertDoesNotThrow(() -> ops.publish("no-sub", "x"));
    }

    @Test
    void client_failsClosedWithShutdownSemantics() {
        MemoryCacheOps ops = new MemoryCacheOps();
        IllegalStateException failure =
                assertThrows(IllegalStateException.class, ops::client);
        assertTrue(failure.getMessage().contains("cache backend shutting down"));
    }

    @Test
    void publish_ignoresMismatchedType() {
        MemoryCacheOps ops = new MemoryCacheOps();
        AtomicReference<String> got = new AtomicReference<>();
        ops.subscribe("ch", String.class, got::set);
        ops.publish("ch", 42);
        assertNull(got.get());
    }

    @Test
    void holder_defaultsToMemory() {
        CacheOps ops = CacheOpsHolder.get();
        assertNotNull(ops);
        assertInstanceOf(MemoryCacheOps.class, ops);
    }

    @Test
    void holder_resetToMemoryIsIdempotentAndKeepsListeners() {
        CacheOpsHolder.resetToMemory();
        CacheOps first = CacheOpsHolder.get();
        AtomicReference<String> got = new AtomicReference<>();
        first.subscribe("ch", String.class, got::set);

        CacheOpsHolder.resetToMemory();

        assertSame(first, CacheOpsHolder.get());
        CacheOpsHolder.get().publish("ch", "still-here");
        assertEquals("still-here", got.get());
    }

    @Test
    void holder_clientAfterResetToMemoryFailsClosed() {
        CacheOpsHolder.resetToMemory();

        IllegalStateException failure = assertThrows(
                IllegalStateException.class, () -> CacheOpsHolder.get().client());
        assertTrue(failure.getMessage().contains("cache backend shutting down"));
    }
}
