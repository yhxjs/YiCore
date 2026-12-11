/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link YcIdempotencyStore} 契约测试（InMemory 实现）。
 */
class YcIdempotencyStoreTest {

    private static final String KEY = "biz-order-O1-pay";
    private static final Duration TTL = Duration.ofHours(24);

    private YcIdempotencyStore store;

    @BeforeEach
    void setUp() {
        store = new InMemoryYcIdempotencyStore();
    }

    @Test
    void tryBegin_firstTrue_secondFalse() {
        IdempotencyRecord pending = pendingRecord();

        assertTrue(store.tryBegin(KEY, pending, TTL));
        assertFalse(store.tryBegin(KEY, pending, TTL));
    }

    @Test
    void get_returnsPendingAfterBegin() {
        IdempotencyRecord pending = pendingRecord();
        assertTrue(store.tryBegin(KEY, pending, TTL));

        IdempotencyRecord got = store.get(KEY);
        assertNotNull(got);
        assertEquals("trace-1", got.getTraceId());
        assertEquals(123L, got.getExecId());
        assertEquals("ACCEPTED", got.getStatus());
        assertNull(got.getSuccess());
        assertEquals("已受理", got.getMessage());
        assertEquals("orderChain", got.getChainName());
    }

    @Test
    void complete_thenGetFinal() {
        assertTrue(store.tryBegin(KEY, pendingRecord(), TTL));

        IdempotencyRecord finalRec = new IdempotencyRecord();
        finalRec.setTraceId("trace-1");
        finalRec.setExecId(123L);
        finalRec.setStatus("SUCCESS");
        finalRec.setSuccess(true);
        finalRec.setMessage("执行成功");
        finalRec.setDurationMs(120L);
        finalRec.setChainName("orderChain");

        store.complete(KEY, finalRec, TTL);

        IdempotencyRecord got = store.get(KEY);
        assertNotNull(got);
        assertEquals("SUCCESS", got.getStatus());
        assertEquals(Boolean.TRUE, got.getSuccess());
        assertEquals(120L, got.getDurationMs());
        assertEquals("执行成功", got.getMessage());
    }

    @Test
    void remove_thenCanBeginAgain() {
        assertTrue(store.tryBegin(KEY, pendingRecord(), TTL));
        assertFalse(store.tryBegin(KEY, pendingRecord(), TTL));

        store.remove(KEY);

        assertTrue(store.tryBegin(KEY, pendingRecord(), TTL));
        IdempotencyRecord got = store.get(KEY);
        assertNotNull(got);
        assertEquals("ACCEPTED", got.getStatus());
    }

    @Test
    void expiredReservationCanBeAcquiredAgain() {
        AtomicLong ticker = new AtomicLong();
        store = new InMemoryYcIdempotencyStore(ticker::get);

        assertTrue(store.tryBegin(KEY, pendingRecord(), Duration.ofNanos(10)));
        ticker.set(9);
        assertFalse(store.tryBegin(KEY, pendingRecord(), Duration.ofNanos(10)));
        ticker.set(10);
        assertTrue(store.tryBegin(KEY, pendingRecord(), Duration.ofNanos(10)));
    }

    @Test
    void accessEvictsAllExpiredKeys() {
        AtomicLong ticker = new AtomicLong();
        InMemoryYcIdempotencyStore inMemory = new InMemoryYcIdempotencyStore(ticker::get);

        IntStream.range(0, 256).forEach(index ->
                assertTrue(inMemory.tryBegin(
                        "expired-" + index, pendingRecord(), Duration.ofNanos(10))));
        assertEquals(256, entryCount(inMemory));

        ticker.set(10);
        assertTrue(inMemory.tryBegin("fresh", pendingRecord(), Duration.ofNanos(10)));

        assertEquals(1, entryCount(inMemory));
        assertNotNull(inMemory.get("fresh"));
    }

    @Test
    void staleExpiryTokenDoesNotDeleteReplacement() {
        AtomicLong ticker = new AtomicLong();
        InMemoryYcIdempotencyStore inMemory = new InMemoryYcIdempotencyStore(ticker::get);
        assertTrue(inMemory.tryBegin(KEY, pendingRecord(), Duration.ofNanos(10)));

        inMemory.complete(KEY, pendingRecord(), Duration.ofNanos(20));
        ticker.set(10);
        assertNull(inMemory.get("maintenance-trigger"));

        assertNotNull(inMemory.get(KEY));
        assertEquals(1, entryCount(inMemory));
    }

    @Test
    void concurrentReservationsHaveExactlyOneWinner() {
        long winners = IntStream.range(0, 100)
                .parallel()
                .filter(ignored -> store.tryBegin(KEY, pendingRecord(), TTL))
                .count();

        assertEquals(1, winners);
    }

    @Test
    void storedAndReturnedRecordsAreDefensiveCopies() {
        IdempotencyRecord pending = pendingRecord();
        assertTrue(store.tryBegin(KEY, pending, TTL));

        pending.setStatus("MUTATED");
        IdempotencyRecord firstRead = store.get(KEY);
        assertEquals("ACCEPTED", firstRead.getStatus());

        firstRead.setStatus("MUTATED");
        assertEquals("ACCEPTED", store.get(KEY).getStatus());
    }

    private static int entryCount(InMemoryYcIdempotencyStore store) {
        return store.size();
    }

    @Test
    void staleCompletionCannotOverwriteAReacquiredReservation() {
        AtomicLong ticker = new AtomicLong();
        store = new InMemoryYcIdempotencyStore(ticker::get);
        IdempotencyRecord old = pendingRecord();
        assertTrue(store.tryBegin(KEY, old, Duration.ofNanos(10)));
        ticker.set(10);
        IdempotencyRecord next = pendingRecord();
        next.setExecId(456L);
        next.setTraceId("trace-2");
        assertTrue(store.tryBegin(KEY, next, TTL));
        old.setStatus("SUCCESS");
        assertThrows(YcIdempotencyStoreException.class, () -> store.complete(KEY, old, TTL));
        assertEquals(next, store.get(KEY));
    }

    @Test
    void completionCannotCreateAReservationOrRewriteATerminalRecord() {
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(KEY, pendingRecord(), TTL));
        assertNull(store.get(KEY));
        assertTrue(store.tryBegin(KEY, pendingRecord(), TTL));
        IdempotencyRecord terminal = pendingRecord();
        terminal.setStatus("SUCCESS");
        store.complete(KEY, terminal, TTL);
        IdempotencyRecord rewritten = pendingRecord();
        rewritten.setStatus("FAILED");
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(KEY, rewritten, TTL));
        assertEquals(terminal, store.get(KEY));
    }

    private static IdempotencyRecord pendingRecord() {
        IdempotencyRecord r = new IdempotencyRecord();
        r.setTraceId("trace-1");
        r.setExecId(123L);
        r.setStatus("ACCEPTED");
        r.setSuccess(null);
        r.setMessage("已受理");
        r.setDurationMs(null);
        r.setChainName("orderChain");
        return r;
    }
}
