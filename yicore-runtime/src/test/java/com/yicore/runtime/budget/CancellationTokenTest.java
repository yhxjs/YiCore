/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CancellationTokenTest {

    @Test
    void cancellationIsIdempotentAndKeepsFirstStableFailure() {
        CancellationSource source = new CancellationSource();
        CancellationToken token = source.token();

        assertTrue(source.cancel("caller stopped execution"));
        RuntimeFailure first = assertThrows(RuntimeFailure.class, () -> token.throwIfCancelled("node-a"));
        assertFalse(source.cancel("later reason"));
        RuntimeFailure second = assertThrows(RuntimeFailure.class, () -> token.throwIfCancelled("node-b"));

        assertTrue(token.isCancelled());
        assertEquals("caller stopped execution", token.reason());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, first.code());
        assertEquals("node-a", first.error().nodeId());
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, second.code());
        assertEquals("caller stopped execution", second.getMessage());
    }

    @Test
    void uncancelledTokenDoesNothing() {
        CancellationToken token = new CancellationSource().token();

        token.throwIfCancelled("node-a");

        assertFalse(token.isCancelled());
    }

    @Test
    void deadlineUsesInjectedClockAndExpiresAtBoundary() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-28T10:00:00Z"));
        Deadline deadline = Deadline.after(Duration.ofSeconds(5), clock);

        clock.advance(Duration.ofMillis(4_999));
        deadline.throwIfExpired("node-a");
        assertEquals(Duration.ofMillis(1), deadline.remaining());

        clock.advance(Duration.ofMillis(1));
        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> deadline.throwIfExpired("node-a"));

        assertEquals(ErrorCodes.RUNTIME_TIMEOUT, failure.code());
        assertEquals("node-a", failure.error().nodeId());
        assertFalse(failure.error().retryable());
        assertEquals(Duration.ZERO, deadline.remaining());
    }

    @Test
    void deadlineRejectsNegativeDuration() {
        assertThrows(IllegalArgumentException.class,
                () -> Deadline.after(Duration.ofMillis(-1), Clock.systemUTC()));
        assertThrows(NullPointerException.class,
                () -> Deadline.after(Duration.ZERO, null));
    }

    @Test
    void deadlineSupportsExplicitUnlimitedInstance() {
        Deadline deadline = Deadline.unlimited(Clock.systemUTC());

        deadline.throwIfExpired("node-a");

        assertEquals(Duration.ofMillis(Long.MAX_VALUE), deadline.remaining());
        assertNotNull(deadline.instant());
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
