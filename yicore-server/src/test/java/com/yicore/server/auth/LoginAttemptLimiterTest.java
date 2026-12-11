/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LoginAttemptLimiterTest {

    private static final String DEVICE_A = "11111111-1111-4111-8111-111111111111";
    private static final String DEVICE_B = "22222222-2222-4222-8222-222222222222";
    private static final String SESSION_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

    @Test
    void addressFailuresDoNotBlockTheSameAccountFromAnotherAddress() {
        TestFixture fixture = fixture(2);
        LoginAttemptContext addressA = context(" Admin ", "203.0.113.10", null, null);
        LoginAttemptContext addressB = context("ADMIN", "198.51.100.8", null, null);

        fixture.limiter().onFailure(addressA);
        fixture.limiter().onFailure(addressA);

        assertRateLimited(() -> fixture.limiter().checkAllowed(addressA));
        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(addressB));
        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(
                context("someone-else", "203.0.113.10", null, null)));
    }

    @Test
    void deviceAndSessionBudgetsFollowTheirSignalsAcrossAddresses() {
        TestFixture fixture = fixture(2);
        LoginAttemptContext original = context(
                "admin", "203.0.113.10", DEVICE_A, SESSION_A);
        fixture.limiter().onFailure(original);
        fixture.limiter().onFailure(original);

        assertRateLimited(() -> fixture.limiter().checkAllowed(
                context("admin", "198.51.100.8", DEVICE_A, null)));
        assertRateLimited(() -> fixture.limiter().checkAllowed(
                context("admin", "198.51.100.8", DEVICE_B, SESSION_A)));
        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(
                context("admin", "198.51.100.8", DEVICE_B, null)));
    }

    @Test
    void invalidOrMissingSignalsNeverEnterSharedBuckets() {
        TestFixture fixture = fixture(1);
        fixture.limiter().onFailure(context("admin", "<unknown>", "bad", "bad"));

        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(
                context("admin", "<unknown>", null, null)));
    }

    @Test
    void distributedFailuresRaiseRiskBelowTheAccountLockThreshold() {
        TestFixture fixture = fixture(5);
        LoginAttemptLimiter.RiskLevel risk = null;
        for (int index = 1; index <= 10; index++) {
            risk = fixture.limiter().onFailure(context(
                    "admin", "203.0.113." + index, null, null));
            if (index == 5) {
                assertEquals(LoginAttemptLimiter.RiskLevel.ELEVATED, risk);
            }
        }

        assertEquals(LoginAttemptLimiter.RiskLevel.HIGH, risk);
        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(
                context("admin", "198.51.100.200", null, null)));
        assertCounter(fixture.registry(), "yicore.auth.login.risk.transitions",
                "level", "elevated", 1);
        assertCounter(fixture.registry(), "yicore.auth.login.risk.transitions",
                "level", "high", 1);
        assertCounter(fixture.registry(), "yicore.auth.login.failures",
                "scope", "account", 10);
        assertCounter(fixture.registry(), "yicore.auth.login.failures",
                "scope", "address", 10);
    }

    @Test
    void successClearsOnlyCurrentScopesAndRetainsAccountRisk() {
        TestFixture fixture = fixture(2);
        LoginAttemptContext current = context(
                "admin", "203.0.113.10", DEVICE_A, SESSION_A);
        LoginAttemptContext other = context(
                "admin", "198.51.100.8", DEVICE_B, null);

        assertEquals(LoginAttemptLimiter.RiskLevel.NORMAL,
                fixture.limiter().onFailure(current));
        fixture.limiter().onFailure(other);
        fixture.limiter().onFailure(other);
        fixture.limiter().onSuccess(current);

        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(current));
        assertRateLimited(() -> fixture.limiter().checkAllowed(other));
        assertEquals(LoginAttemptLimiter.RiskLevel.HIGH,
                fixture.limiter().onFailure(context(
                        "admin", "192.0.2.20", null, null)));
    }

    @Test
    void expiredWindowRestoresTheBudget() {
        TestFixture fixture = fixture(1);
        LoginAttemptContext attempt = context(
                "admin", "203.0.113.10", DEVICE_A, SESSION_A);
        fixture.limiter().onFailure(attempt);

        assertRateLimited(() -> fixture.limiter().checkAllowed(attempt));
        fixture.clock().advance(Duration.ofMinutes(10));
        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(attempt));
    }

    @Test
    void twoLimitersUsingOneStoreShareTheFailureBudget() {
        MutableClock clock = new MutableClock(Instant.parse("2026-08-05T04:00:00Z"));
        LoginFailureStore sharedStore = new LocalLoginFailureStore(
                Duration.ofMinutes(10), 100, clock);
        LoginAttemptLimiter first = new LoginAttemptLimiter(
                2, sharedStore, LoginProtectionMetrics.noop());
        LoginAttemptLimiter second = new LoginAttemptLimiter(
                2, sharedStore, LoginProtectionMetrics.noop());
        LoginAttemptContext attempt = context(
                "admin", "203.0.113.10", DEVICE_A, SESSION_A);

        first.onFailure(attempt);
        second.onFailure(attempt);

        assertRateLimited(() -> first.checkAllowed(attempt));
        assertRateLimited(() -> second.checkAllowed(attempt));
    }

    @Test
    void unlockInvalidatesEveryOldScopeAndAccountRisk() {
        TestFixture fixture = fixture(2);
        LoginAttemptContext blocked = context(
                "admin", "203.0.113.10", DEVICE_A, SESSION_A);
        fixture.limiter().onFailure(blocked);
        assertEquals(LoginAttemptLimiter.RiskLevel.ELEVATED,
                fixture.limiter().onFailure(blocked));
        assertRateLimited(() -> fixture.limiter().checkAllowed(blocked));

        assertEquals(1, fixture.limiter().unlock(" ADMIN "));

        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(blocked));
        assertEquals(LoginAttemptLimiter.RiskLevel.NORMAL,
                fixture.limiter().onFailure(context(
                        "admin", "198.51.100.8", DEVICE_B, null)));
    }

    @Test
    void generationRotationIsVisibleToAnotherLimiterUsingTheSameStore() {
        MutableClock clock = new MutableClock(Instant.parse("2026-08-05T04:00:00Z"));
        LoginFailureStore sharedStore = new LocalLoginFailureStore(
                Duration.ofMinutes(10), 100, clock);
        LoginAttemptLimiter first = new LoginAttemptLimiter(
                1, sharedStore, LoginProtectionMetrics.noop());
        LoginAttemptLimiter second = new LoginAttemptLimiter(
                1, sharedStore, LoginProtectionMetrics.noop());
        LoginAttemptContext attempt = context(
                "admin", "203.0.113.10", DEVICE_A, SESSION_A);
        first.onFailure(attempt);
        assertRateLimited(() -> second.checkAllowed(attempt));

        first.unlock("admin");

        assertDoesNotThrow(() -> second.checkAllowed(attempt));
    }

    @Test
    void oldestWindowsAreEvictedWhenCapacityIsReached() {
        MutableClock clock = new MutableClock(Instant.parse("2026-08-05T04:00:00Z"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(
                1,
                new LocalLoginFailureStore(Duration.ofMinutes(10), 2, clock),
                new LoginProtectionMetrics(registry));
        LoginAttemptContext first = context("first", "203.0.113.1", null, null);
        LoginAttemptContext second = context("second", "203.0.113.2", null, null);
        LoginAttemptContext third = context("third", "203.0.113.3", null, null);
        limiter.onFailure(first);
        limiter.onFailure(second);
        limiter.onFailure(third);

        assertDoesNotThrow(() -> limiter.checkAllowed(first));
        assertRateLimited(() -> limiter.checkAllowed(third));
    }

    @Test
    void accountLocksAtOneHundredFailuresAndIncludesAlreadyAdmittedFailures() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-04T00:00:00Z"));
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(5, Duration.ofMinutes(15), 10_000, clock);
        for (int index = 1; index <= 99; index++) {
            LoginAttemptContext attempt = context("admin", "203.0.113." + index, null, null);
            limiter.acquire(attempt);
            try {
                limiter.checkAllowed(attempt);
                limiter.onFailure(attempt);
            } finally {
                limiter.release();
            }
        }
        LoginAttemptContext fresh = context("admin", "198.51.100.1", null, null);
        assertDoesNotThrow(() -> limiter.checkAllowed(fresh));
        LoginAttemptContext hundredth = context("admin", "198.51.100.2", null, null);
        LoginAttemptContext concurrent = context("admin", "198.51.100.3", null, null);
        limiter.acquire(hundredth);
        limiter.acquire(concurrent);
        try {
            limiter.checkAllowed(hundredth);
            limiter.checkAllowed(concurrent);
            limiter.onFailure(hundredth);
            assertEquals(429, assertThrows(BizException.class, () -> limiter.checkAllowed(fresh)).getCode());
            limiter.onFailure(concurrent);
            assertEquals(429, assertThrows(BizException.class, () -> limiter.checkAllowed(fresh)).getCode());
            assertDoesNotThrow(() -> limiter.checkAllowed(context("other", "198.51.100.1", null, null)));
        } finally {
            limiter.release();
            limiter.release();
        }
        clock.advance(Duration.ofMinutes(15));
        assertDoesNotThrow(() -> limiter.checkAllowed(fresh));
    }

    @Test
    void passwordChangesShareLoginComputingCapacityAndRecoverAfterRelease() {
        var limiter = new LoginAttemptLimiter();
        var attempt = context("admin", "203.0.113.1", null, null);
        for (int index = 0; index < 4; index++) limiter.acquire(attempt);
        try {
            assertEquals(429, assertThrows(BizException.class, () -> limiter.acquirePasswordChange(1)).getCode());
        } finally {
            for (int index = 0; index < 4; index++) limiter.release();
        }
        limiter.acquirePasswordChange(1);
        limiter.release();
        for (int index = 0; index < 4; index++) limiter.acquirePasswordChange(index + 2);
        try {
            assertEquals(429, assertThrows(BizException.class, () -> limiter.acquire(attempt)).getCode());
        } finally {
            for (int index = 0; index < 4; index++) limiter.release();
        }
        for (int index = 0; index < 4; index++) limiter.acquirePasswordWrite(10);
        try {
            assertEquals(429, assertThrows(BizException.class, () -> limiter.acquire(attempt)).getCode());
            assertEquals(429, assertThrows(BizException.class, () -> limiter.acquirePasswordChange(20)).getCode());
        } finally {
            for (int index = 0; index < 4; index++) limiter.release();
        }
    }

    @Test
    void passwordChangeAccountWindowIsSharedIndependentOfLoginUnlockAndExpires() {
        var clock = new MutableClock(Instant.parse("2026-12-09T00:00:00Z"));
        var store = new LocalLoginFailureStore(Duration.ofMinutes(15), 100, clock);
        var first = new LoginAttemptLimiter(2, store);
        var second = new LoginAttemptLimiter(2, store);
        first.acquirePasswordChange(42); first.release();
        second.acquirePasswordChange(42); second.release();
        first.unlock("admin");
        assertEquals(429, assertThrows(BizException.class, () -> first.acquirePasswordChange(42)).getCode());
        assertEquals(429, assertThrows(BizException.class, () -> second.acquirePasswordChange(42)).getCode());
        clock.advance(Duration.ofMinutes(15));
        second.acquirePasswordChange(42); second.release();
        first.acquirePasswordChange(43); first.release();
    }

    private static TestFixture fixture(int maxFailures) {
        MutableClock clock = new MutableClock(Instant.parse("2026-08-05T04:00:00Z"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LoginFailureStore store = new LocalLoginFailureStore(
                Duration.ofMinutes(10), 100, clock);
        return new TestFixture(
                new LoginAttemptLimiter(
                        maxFailures, store, new LoginProtectionMetrics(registry)),
                registry,
                clock);
    }

    private static LoginAttemptContext context(
            String username,
            String address,
            String deviceId,
            String sessionId) {
        return LoginAttemptContext.from(username, address, deviceId, sessionId);
    }

    private static void assertCounter(
            SimpleMeterRegistry registry,
            String name,
            String tagName,
            String tagValue,
            double expected) {
        assertEquals(expected, registry.get(name).tag(tagName, tagValue).counter().count());
    }

    private static void assertRateLimited(org.junit.jupiter.api.function.Executable action) {
        BizException failure = assertThrows(BizException.class, action);
        assertEquals(429, failure.getCode());
        assertEquals("登录尝试过于频繁，请稍后再试", failure.getMessage());
    }

    private record TestFixture(
            LoginAttemptLimiter limiter,
            SimpleMeterRegistry registry,
            MutableClock clock) {
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
