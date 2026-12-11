/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.OutputStreamAppender;
import com.yicore.common.exception.BizException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SecurityAuditLogOutputTest {

    @Test
    void defaultEncoderPreservesUnlockFieldsAndSanitizesTheReason() throws Exception {
        var auth = mock(AuthService.class);
        when(auth.resolveActiveUsername("audit-admin")).thenReturn("audit-admin");
        var limiter = new LoginAttemptLimiter(5, Duration.ofMinutes(15), 100, Clock.systemUTC());
        var service = new LoginProtectionUnlockService(auth, limiter, LoginProtectionMetrics.noop(), true);
        Logger source = (Logger) LoggerFactory.getLogger(LoginProtectionUnlockService.class);
        try (var output = new AuditOutput(source)) {
            service.unlockApi("audit-admin", "203.0.113.20", "INC-123\r\n\t reviewed");
            String rendered = output.text();
            assertTrue(rendered.contains("event=\"login_protection_unlock\""));
            assertTrue(rendered.contains("channel=\"api\""));
            assertTrue(rendered.contains("outcome=\"success\""));
            assertTrue(rendered.contains("operatorRef=\"" + LoginAttemptLimiter.accountReference("audit-admin") + "\""));
            assertTrue(rendered.contains("targetRef=\"" + LoginAttemptLimiter.accountReference("audit-admin") + "\""));
            assertTrue(rendered.contains("sourceRef=\"" + LoginAttemptLimiter.reference("203.0.113.20") + "\""));
            assertTrue(rendered.contains("reason=\"INC-123 reviewed\""));
            assertEquals(1, rendered.lines().count());
            assertFalse(rendered.contains("audit-admin"));
            assertFalse(rendered.contains("203.0.113.20"));
        }
    }

    @Test
    void defaultEncoderKeepsRejectionOutcomeAndFailure() throws Exception {
        var limiter = new LoginAttemptLimiter(5, Duration.ofMinutes(15), 100, Clock.systemUTC());
        var service = new LoginProtectionUnlockService(mock(AuthService.class), limiter, LoginProtectionMetrics.noop(), true);
        Logger source = (Logger) LoggerFactory.getLogger(LoginProtectionUnlockService.class);
        try (var output = new AuditOutput(source)) {
            assertThrows(BizException.class, () -> service.unlockApi("audit-admin", "203.0.113.20", " "));
            assertTrue(output.text().contains("outcome=\"failure\""));
            assertTrue(output.text().contains("failure=\"missing_reason\""));
            assertTrue(output.text().contains("reason=\"<missing>\""));
        }
    }

    @Test
    void defaultEncoderRedactsSecretsInFreeTextReasons() throws Exception {
        var auth = mock(AuthService.class);
        when(auth.resolveActiveUsername("audit-admin")).thenReturn("audit-admin");
        var limiter = new LoginAttemptLimiter(5, Duration.ofMinutes(15), 100, Clock.systemUTC());
        var service = new LoginProtectionUnlockService(auth, limiter, LoginProtectionMetrics.noop(), true);
        Logger source = (Logger) LoggerFactory.getLogger(LoginProtectionUnlockService.class);
        try (var output = new AuditOutput(source)) {
            service.unlockApi("audit-admin", "203.0.113.20",
                    "INC-123 password=never-log-this-password token=never-log-this-token");
            String rendered = output.text();
            assertTrue(rendered.contains("INC-123"));
            assertFalse(rendered.contains("never-log-this-password"));
            assertFalse(rendered.contains("never-log-this-token"));
            assertEquals(1, rendered.lines().count());
        }
    }

    @Test
    void defaultEncoderPreservesAccountRiskTransitionFields() throws Exception {
        Logger source = (Logger) LoggerFactory.getLogger(LoginAttemptLimiter.class);
        try (var output = new AuditOutput(source)) {
            var limiter = new LoginAttemptLimiter(5, Duration.ofMinutes(15), 100, Clock.systemUTC());
            var attempt = LoginAttemptContext.from("audit-admin", "203.0.113.20", null, null);
            for (int count = 0; count < 5; count++) limiter.onFailure(attempt);
            assertTrue(output.text().contains("event=\"login_risk_transition\""));
            assertTrue(output.text().contains("accountRef=\"" + LoginAttemptLimiter.accountReference("audit-admin") + "\""));
            assertTrue(output.text().contains("level=\"elevated\""));
            assertTrue(output.text().contains("failures=\"5\""));
        }
    }

    /** Uses the actual production appender and encoder, not just the event object. */
    private static final class AuditOutput implements AutoCloseable {
        private final Logger source;
        private final LoggerContext context = new LoggerContext();
        private final OutputStreamAppender<ILoggingEvent> appender;
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();

        @SuppressWarnings("unchecked")
        private AuditOutput(Logger source) throws Exception {
            this.source = source;
            context.setMDCAdapter(new LogbackMDCAdapter());
            var configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(SecurityAuditLogOutputTest.class.getResource("/logback-spring.xml"));
            appender = (OutputStreamAppender<ILoggingEvent>) context.getLogger(Logger.ROOT_LOGGER_NAME)
                    .getAppender("CONSOLE");
            appender.setOutputStream(output);
            source.addAppender(appender);
        }

        private String text() {
            return output.toString(StandardCharsets.UTF_8);
        }

        @Override
        public void close() {
            source.detachAppender(appender);
            context.stop();
        }
    }
}
