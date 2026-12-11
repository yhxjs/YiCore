/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import jakarta.validation.Validation;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InteractionPropertiesValidationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void rejectsReplayWindowsThatOutliveNonceRetentionAtStartup() {
        assertStartupFailure("yicore.interaction.allowed-clock-skew=10m",
                "yicore.interaction.nonce-ttl=10m");
        assertStartupFailure("yicore.interaction.allowed-clock-skew=5m",
                "yicore.interaction.nonce-ttl=10m");
        assertStartupFailure("yicore.interaction.allowed-clock-skew=5m",
                "yicore.interaction.nonce-ttl=600500ms");
        assertStartupFailure("yicore.interaction.allowed-clock-skew=-1s");
        assertStartupFailure("yicore.interaction.nonce-ttl=0s");
        assertStartupFailure("yicore.interaction.nonce-ttl=P200000D");
    }

    @Test
    void acceptsDefaultsAndSafeCustomWindow() {
        contextRunner.run(context -> {
            assertNull(context.getStartupFailure());
            InteractionProperties defaults = context.getBean(InteractionProperties.class);
            assertEquals(Duration.ofMinutes(5), defaults.getAllowedClockSkew());
            assertEquals(Duration.ofMinutes(11), defaults.getNonceTtl());
            assertEquals(1024 * 1024, defaults.getMaxWebhookRequestBytes());
        });
        contextRunner.withPropertyValues(
                "yicore.interaction.allowed-clock-skew=10m",
                "yicore.interaction.nonce-ttl=21m")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(Duration.ofMinutes(21),
                            context.getBean(InteractionProperties.class).getNonceTtl());
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, Integer.MAX_VALUE})
    void rejectsInvalidWebhookBodyLimitsAtStartup(int limit) {
        assertStartupFailure("yicore.interaction.max-webhook-request-bytes=" + limit);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 1024 * 1024, Integer.MAX_VALUE - 1})
    void acceptsLegalWebhookBodyLimitBoundariesAtStartup(int limit) {
        contextRunner.withPropertyValues("yicore.interaction.max-webhook-request-bytes=" + limit)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(limit, context.getBean(InteractionProperties.class).getMaxWebhookRequestBytes());
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, Integer.MAX_VALUE})
    void validatorReportsWebhookPropertyAndAllowedRange(int limit) {
        InteractionProperties properties = new InteractionProperties();
        properties.setMaxWebhookRequestBytes(limit);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var violations = factory.getValidator().validate(properties);
            assertEquals(1, violations.size());
            var violation = violations.iterator().next();
            assertEquals("maxWebhookRequestBytes", violation.getPropertyPath().toString());
            assertTrue(violation.getMessage().contains("yicore.interaction.max-webhook-request-bytes"));
            assertTrue(violation.getMessage().contains("1..2147483646"));
        }
    }

    private void assertStartupFailure(String... properties) {
        contextRunner.withPropertyValues(properties).run(context ->
                assertNotNull(context.getStartupFailure(),
                        () -> "expected startup failure for " + String.join(", ", properties)));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(InteractionProperties.class)
    static class PropertiesConfiguration {
    }
}
