/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.gateway;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static com.yicore.gateway.GatewayNonceCache.Reservation.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayNonceCacheTest {
    @Test void defaultCapacityAdmitsMoreThanTheFormerTenThousandCallLimit() {
        var cache = new GatewayNonceCache(GatewayClient.Config.DEFAULT_NONCE_CAPACITY, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        for (int i = 0; i < 10_001; i++) assertEquals(ACCEPTED, cache.reserve("nonce-" + i, 0));
        assertEquals(REPLAY, cache.reserve("nonce-0", 0));
    }

    @Test void capacityRejectsNewCallsWithoutEvictingLiveReplayProtection() {
        var clock = new MutableClock();
        var cache = new GatewayNonceCache(2, clock);
        assertEquals(ACCEPTED, cache.reserve("first", 0));
        clock.millis = 1;
        assertEquals(ACCEPTED, cache.reserve("second", 0));
        assertEquals(FULL, cache.reserve("third", 0));
        assertEquals(REPLAY, cache.reserve("first", 0));
        clock.millis = 600_001;
        assertEquals(ACCEPTED, cache.reserve("third", 0));
        assertEquals(REPLAY, cache.reserve("second", 0));
        assertEquals(FULL, cache.reserve("fourth", 0));
    }

    @Test void retainsNonceThroughTheInclusiveFutureTimestampValidityBoundary() {
        var clock = new MutableClock();
        var cache = new GatewayNonceCache(1, clock);
        assertEquals(ACCEPTED, cache.reserve("future-signed-request", 300_000));
        // Signed at admission + 300 seconds, still accepted by verification at + 600 seconds.
        clock.millis = 600_000;
        assertEquals(REPLAY, cache.reserve("future-signed-request", 300_000));
        assertEquals(FULL, cache.reserve("new-request", 0));
        clock.millis++;
        assertEquals(ACCEPTED, cache.reserve("new-request", 0));
    }

    @Test void wallClockRollbackNeverExpiresNewerEntriesPrematurely() {
        var clock = new MutableClock();
        var cache = new GatewayNonceCache(2, clock);
        clock.millis = 1_000;
        assertEquals(ACCEPTED, cache.reserve("first", 0));
        clock.millis = 0;
        assertEquals(ACCEPTED, cache.reserve("after-rollback", 0));
        clock.millis = 600_001;
        assertEquals(REPLAY, cache.reserve("after-rollback", 0));
        assertEquals(FULL, cache.reserve("third", 0));
        clock.millis = 601_001;
        assertEquals(ACCEPTED, cache.reserve("third", 0));
        assertEquals(ACCEPTED, cache.reserve("fourth", 0));
    }

    @Test void rollbackBetweenSignatureVerificationAndReservationKeepsItsFullValidity() {
        var clock = new MutableClock();
        var cache = new GatewayNonceCache(1, clock);
        // Verified at 1,000 with the maximum future skew, then the clock rolls back to zero.
        assertEquals(ACCEPTED, cache.reserve("verified-before-rollback", 301_000));
        clock.millis = 600_001;
        assertEquals(REPLAY, cache.reserve("verified-before-rollback", 301_000));
        clock.millis = 601_000;
        assertEquals(REPLAY, cache.reserve("verified-before-rollback", 301_000));
        clock.millis++;
        assertEquals(ACCEPTED, cache.reserve("next", clock.millis));
    }

    @Test void sustainedConfiguredTrafficContinuesAcrossACompleteReplayWindow() {
        var clock = new MutableClock();
        var cache = new GatewayNonceCache(150_000, clock);
        // 200 new calls/second for 12 simulated minutes, including expiry and replenishment.
        for (int second = 0; second < 720; second++) {
            clock.millis = second * 1_000L;
            for (int call = 0; call < 200; call++)
                assertEquals(ACCEPTED, cache.reserve(second + "-" + call, clock.millis));
        }
        assertEquals(REPLAY, cache.reserve("719-0", clock.millis));
        assertEquals(ACCEPTED, cache.reserve("0-0", clock.millis));
    }

    @Test void concurrentReplayHasExactlyOneAdmission() throws Exception {
        var cache = new GatewayNonceCache(100, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var results = race(cache, true);
        assertEquals(1, results.stream().filter(r -> r == ACCEPTED).count());
        assertEquals(31, results.stream().filter(r -> r == REPLAY).count());
    }

    @Test void concurrentDistinctRequestsCannotOverrunCapacity() throws Exception {
        var cache = new GatewayNonceCache(7, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var results = race(cache, false);
        assertEquals(7, results.stream().filter(r -> r == ACCEPTED).count());
        assertEquals(25, results.stream().filter(r -> r == FULL).count());
    }

    private static List<GatewayNonceCache.Reservation> race(GatewayNonceCache cache, boolean duplicate) throws Exception {
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var calls = new ArrayList<Callable<GatewayNonceCache.Reservation>>();
            for (int i = 0; i < 32; i++) {
                String nonce = duplicate ? "same" : "nonce-" + i;
                calls.add(() -> { assertTrue(gate.await(5, TimeUnit.SECONDS)); return cache.reserve(nonce, 0); });
            }
            var pending = calls.stream().map(executor::submit).toList();
            gate.countDown();
            var results = new ArrayList<GatewayNonceCache.Reservation>();
            for (var future : pending) results.add(future.get(5, TimeUnit.SECONDS));
            return results;
        }
    }

    private static final class MutableClock extends Clock {
        long millis;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
}

