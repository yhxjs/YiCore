/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yicore.common.exception.BizException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LoginProtectionUnlockServiceTest {

    private static final String USERNAME = "sensitive-admin";
    private static final String ADDRESS = "203.0.113.77";
    private static final String DEVICE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String SESSION_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String PASSWORD = "never-log-this-password";
    private static final String TOKEN = "never-log-this-token";

    private final List<ListAppender<ILoggingEvent>> appenders = new ArrayList<>();

    @AfterEach
    void detachAppenders() {
        Logger logger = (Logger) LoggerFactory.getLogger(LoginProtectionUnlockService.class);
        appenders.forEach(logger::detachAppender);
    }

    @Test
    void apiUnlockRotatesGenerationAndEmitsOneSanitizedAuditEvent() {
        TestFixture fixture = fixture(true, localStore());
        LoginAttemptContext blocked = LoginAttemptContext.from(
                USERNAME, ADDRESS, DEVICE_ID, SESSION_ID);
        fixture.limiter().onFailure(blocked);
        assertThrows(BizException.class, () -> fixture.limiter().checkAllowed(blocked));

        fixture.service().unlockApi(USERNAME, ADDRESS, "  INC-17\t\n reviewed  ");

        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(blocked));
        assertCounter(fixture.registry(), "api", "success", 1);
        ILoggingEvent event = onlyEvent(fixture);
        Map<String, String> fields = fields(event);
        assertEquals("login_protection_unlock", fields.get("event"));
        assertEquals("api", fields.get("channel"));
        assertEquals("success", fields.get("outcome"));
        assertEquals(LoginAttemptLimiter.accountReference(USERNAME), fields.get("operatorRef"));
        assertEquals(LoginAttemptLimiter.accountReference(USERNAME), fields.get("targetRef"));
        assertEquals(LoginAttemptLimiter.reference(ADDRESS), fields.get("sourceRef"));
        assertEquals("INC-17 reviewed", fields.get("reason"));
        assertFalse(fields.containsKey("failure"));

        String serialized = event.getFormattedMessage() + fields;
        for (String forbidden : List.of(
                USERNAME, ADDRESS, DEVICE_ID, SESSION_ID, PASSWORD, TOKEN)) {
            assertFalse(serialized.contains(forbidden));
        }
    }

    @Test
    void startupAliasUnlocksTheStoredAccountAndAuditsTheSameIdentity() {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.eq("ádmin")))
                .thenReturn(List.of("admin"));
        AuthService auth = new AuthService(jdbc, mock(com.yicore.server.security.JwtService.class));
        TestFixture fixture = fixture(true, localStore());
        LoginAttemptContext canonical = LoginAttemptContext.from("admin", ADDRESS, null, null);
        fixture.limiter().onFailure(canonical);
        assertThrows(BizException.class, () -> fixture.limiter().checkAllowed(canonical));
        var service = new LoginProtectionUnlockService(auth, fixture.limiter(),
                new LoginProtectionMetrics(fixture.registry()), true);

        service.unlockStartup("ádmin", "INC-17", true);

        assertDoesNotThrow(() -> fixture.limiter().checkAllowed(canonical));
        assertEquals(LoginAttemptLimiter.accountReference("admin"), fields(onlyEvent(fixture)).get("targetRef"));
        assertCounter(fixture.registry(), "startup", "success", 1);
    }

    @Test
    void blankReasonIsRejectedAndAudited() {
        TestFixture fixture = fixture(true, localStore());

        BizException failure = assertThrows(
                BizException.class,
                () -> fixture.service().unlockApi(USERNAME, ADDRESS, " \t\n "));

        assertEquals(400, failure.getCode());
        assertFailure(fixture, "api", "missing_reason", "<missing>");
        verify(fixture.authService(), never()).resolveActiveUsername(USERNAME);
    }

    @Test
    void overlongReasonIsRejectedAndAudited() {
        TestFixture fixture = fixture(true, localStore());

        BizException failure = assertThrows(
                BizException.class,
                () -> fixture.service().unlockApi(USERNAME, ADDRESS, "x".repeat(257)));

        assertEquals(400, failure.getCode());
        assertFailure(fixture, "api", "invalid_reason", "<invalid>");
        verify(fixture.authService(), never()).resolveActiveUsername(USERNAME);
    }

    @Test
    void disabledStartupUnlockIsRejectedAndAudited() {
        TestFixture fixture = fixture(true, localStore());

        BizException failure = assertThrows(
                BizException.class,
                () -> fixture.service().unlockStartup(USERNAME, "INC-17", false));

        assertEquals(403, failure.getCode());
        assertFailure(fixture, "startup", "disabled", "INC-17");
        verify(fixture.authService(), never()).resolveActiveUsername(USERNAME);
    }

    @Test
    void unknownTargetIsRejectedAndAudited() {
        TestFixture fixture = fixture(false, localStore());

        BizException failure = assertThrows(
                BizException.class,
                () -> fixture.service().unlockApi(USERNAME, ADDRESS, "INC-17"));

        assertEquals(404, failure.getCode());
        assertFailure(fixture, "api", "target_not_found", "INC-17");
    }

    @Test
    void storeFailureReturnsGenericErrorAndAuditsWithoutExceptionText() {
        LoginFailureStore brokenStore = new DelegatingFailureStore(localStore()) {
            @Override
            public long advanceGeneration(String key) {
                throw new IllegalStateException("secret storage failure details");
            }
        };
        TestFixture fixture = fixture(true, brokenStore);

        BizException failure = assertThrows(
                BizException.class,
                () -> fixture.service().unlockApi(USERNAME, ADDRESS, "INC-17"));

        assertEquals(500, failure.getCode());
        assertEquals("登录保护解锁失败", failure.getMessage());
        assertFailure(fixture, "api", "store_error", "INC-17");
        String serialized = onlyEvent(fixture).getFormattedMessage() + fields(onlyEvent(fixture));
        assertFalse(serialized.contains("secret storage failure details"));
    }

    private TestFixture fixture(boolean active, LoginFailureStore store) {
        AuthService authService = mock(AuthService.class);
        when(authService.resolveActiveUsername(USERNAME)).thenReturn(active ? USERNAME : null);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LoginProtectionMetrics metrics = new LoginProtectionMetrics(registry);
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(1, store, metrics);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(LoginProtectionUnlockService.class)).addAppender(appender);
        appenders.add(appender);
        return new TestFixture(
                new LoginProtectionUnlockService(authService, limiter, metrics, true),
                authService,
                limiter,
                registry,
                appender);
    }

    private static LoginFailureStore localStore() {
        return new LocalLoginFailureStore(
                Duration.ofMinutes(15), 100, Clock.systemUTC());
    }

    private static void assertFailure(
            TestFixture fixture,
            String channel,
            String failure,
            String reason) {
        assertCounter(fixture.registry(), channel, "failure", 1);
        Map<String, String> fields = fields(onlyEvent(fixture));
        assertEquals("login_protection_unlock", fields.get("event"));
        assertEquals(channel, fields.get("channel"));
        assertEquals("failure", fields.get("outcome"));
        assertEquals(failure, fields.get("failure"));
        assertEquals(reason, fields.get("reason"));
        assertFalse(fields.get("operatorRef").isBlank());
        assertFalse(fields.get("targetRef").isBlank());
        assertFalse(fields.get("sourceRef").isBlank());
    }

    private static void assertCounter(
            SimpleMeterRegistry registry,
            String channel,
            String outcome,
            double expected) {
        assertEquals(expected, registry.get("yicore.auth.login.unlocks")
                .tags("channel", channel, "outcome", outcome)
                .counter()
                .count());
    }

    private static ILoggingEvent onlyEvent(TestFixture fixture) {
        assertEquals(1, fixture.appender().list.size());
        return fixture.appender().list.get(0);
    }

    private static Map<String, String> fields(ILoggingEvent event) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (KeyValuePair pair : event.getKeyValuePairs()) {
            fields.put(pair.key, String.valueOf(pair.value));
        }
        return fields;
    }

    private record TestFixture(
            LoginProtectionUnlockService service,
            AuthService authService,
            LoginAttemptLimiter limiter,
            SimpleMeterRegistry registry,
            ListAppender<ILoggingEvent> appender) {
    }

    private static class DelegatingFailureStore implements LoginFailureStore {
        private final LoginFailureStore delegate;

        private DelegatingFailureStore(LoginFailureStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public long failures(String key) {
            return delegate.failures(key);
        }

        @Override
        public long increment(String key) {
            return delegate.increment(key);
        }

        @Override
        public void remove(String key) {
            delegate.remove(key);
        }

        @Override
        public long generation(String key) {
            return delegate.generation(key);
        }

        @Override
        public long advanceGeneration(String key) {
            return delegate.advanceGeneration(key);
        }
    }
}
