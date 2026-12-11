/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LoginResourceConfigurationTest {
    @Test
    void configuredSourceAndConcurrentLimitsTakeEffectIndependently() {
        new ApplicationContextRunner().withUserConfiguration(LoginAttemptLimiter.class)
                .withBean(LoginProtectionMetrics.class, LoginProtectionMetrics::noop)
                .withPropertyValues("yicore.security.login-protection.source-max-requests=2",
                        "yicore.security.login-protection.source-window-seconds=1",
                        "yicore.security.login-protection.max-concurrent=1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LoginAttemptLimiter limiter = context.getBean(LoginAttemptLimiter.class);
                    var sourceA = LoginAttemptContext.from("account-a", "203.0.113.10", null, null);
                    var sourceB = LoginAttemptContext.from("account-b", "198.51.100.8", null, null);
                    limiter.acquire(sourceA);
                    try {
                        assertEquals(429, assertThrows(BizException.class, () -> limiter.acquire(sourceB)).getCode());
                    } finally {
                        limiter.release();
                    }
                    limiter.acquire(sourceA);
                    limiter.release();
                    assertEquals(429, assertThrows(BizException.class, () -> limiter.acquire(
                            LoginAttemptContext.from("new-account", "203.0.113.10", null, null))).getCode());
                    limiter.acquire(sourceB);
                    limiter.release();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"source-max-requests=0", "source-window-seconds=0", "max-concurrent=0",
            "source-max-requests=-1", "source-window-seconds=-1", "max-concurrent=-1"})
    void startupRejectsNonPositiveResourceBudgets(String property) {
        new ApplicationContextRunner().withUserConfiguration(LoginAttemptLimiter.class)
                .withBean(LoginProtectionMetrics.class, LoginProtectionMetrics::noop)
                .withPropertyValues("yicore.security.login-protection." + property)
                .run(context -> assertThat(context).hasFailed());
    }
}
