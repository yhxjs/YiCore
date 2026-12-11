/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.gateway;

import java.time.Clock;
import java.util.LinkedHashMap;

/** Bounded replay window; live nonces must never be evicted to admit new calls. */
final class GatewayNonceCache {
    // A request signed five minutes ahead remains valid for ten minutes after admission.
    private static final long RETENTION_MILLIS = 600_000;
    enum Reservation { ACCEPTED, REPLAY, FULL }

    private final int capacity;
    private final Clock clock;
    private final LinkedHashMap<String, Long> nonces = new LinkedHashMap<>();
    private long lastExpiry = Long.MIN_VALUE;

    GatewayNonceCache(int capacity, Clock clock) {
        this.capacity = capacity;
        this.clock = clock;
    }

    synchronized Reservation reserve(String nonce, long verifiedTimestamp) {
        long now = clock.millis();
        var entries = nonces.entrySet().iterator();
        while (entries.hasNext()) {
            if (entries.next().getValue() >= now) break;
            entries.remove();
        }
        if (nonces.containsKey(nonce)) return Reservation.REPLAY;
        if (nonces.size() >= capacity) return Reservation.FULL;
        // Keep insertion and expiry order aligned if the wall clock moves backwards.
        // Verification may precede a wall-clock rollback; also cover that signature's validity.
        lastExpiry = Math.max(lastExpiry, Math.max(now + RETENTION_MILLIS, verifiedTimestamp + RETENTION_MILLIS / 2));
        nonces.put(nonce, lastExpiry);
        return Reservation.ACCEPTED;
    }
}
