/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionPropertiesValidationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void invalidConfigurationFailsDuringContextStartup() {
        assertStartupFailure("yicore.execution.async.backoff-ms=1000,5s");
        assertStartupFailure("yicore.execution.async.backoff-ms=1000,-1");
        assertStartupFailure("yicore.execution.async.backoff-ms=86400001");
        assertStartupFailure("yicore.execution.idempotency.ttl-hours=-1");
        assertStartupFailure("yicore.execution.async.max-pending-jobs=0");
        assertStartupFailure("yicore.execution.async.max-pending-jobs-per-consumer=0");
        assertStartupFailure(
                "yicore.execution.async.core-pool-size=8",
                "yicore.execution.async.max-pool-size=4");
        assertStartupFailure(
                "yicore.execution.async.heartbeat-delay-ms=60000",
                "yicore.execution.async.lease-duration-ms=60000");
        assertStartupFailure(
                "yicore.execution.callback.heartbeat-delay-ms=60000",
                "yicore.execution.callback.lease-duration-ms=60000");
        assertStartupFailure(
                "yicore.execution.callback.worker-threads=3",
                "yicore.execution.callback.max-in-flight=2");
    }

    @Test
    void backoffSetterRejectsEmptySequenceImmediately() {
        ExecutionProperties.Async async = new ExecutionProperties.Async();

        assertThrows(IllegalArgumentException.class, () -> async.setBackoffMs(" , "));
    }

    @Test
    void validBoundaryConfigurationBindsImmutableDurations() {
        contextRunner.withPropertyValues(
                        "yicore.execution.async.core-pool-size=1",
                        "yicore.execution.async.max-pool-size=1",
                        "yicore.execution.async.heartbeat-delay-ms=999",
                        "yicore.execution.async.lease-duration-ms=1000",
                        "yicore.execution.async.backoff-ms=0,1000",
                        "yicore.execution.callback.worker-threads=1",
                        "yicore.execution.callback.max-in-flight=1",
                        "yicore.execution.callback.heartbeat-delay-ms=999",
                        "yicore.execution.callback.lease-duration-ms=1000",
                        "yicore.execution.callback.backoff-ms=0,2000")
                .run(context -> {
                    assertFalse(context.getStartupFailure() != null);
                    ExecutionProperties properties = context.getBean(ExecutionProperties.class);
                    List<Duration> asyncBackoff = properties.getAsync().backoffMsList();
                    List<Duration> callbackBackoff = properties.getCallback().backoffMsList();

                    assertEquals(List.of(Duration.ZERO, Duration.ofSeconds(1)), asyncBackoff);
                    assertEquals(List.of(Duration.ZERO, Duration.ofSeconds(2)), callbackBackoff);
                    assertThrows(UnsupportedOperationException.class,
                            () -> asyncBackoff.add(Duration.ofSeconds(3)));
                });
    }

    private void assertStartupFailure(String... properties) {
        contextRunner.withPropertyValues(properties).run(context -> {
            assertTrue(context.getStartupFailure() != null,
                    () -> "expected startup failure for " + String.join(", ", properties));
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ExecutionProperties.class)
    static class PropertiesConfiguration {
    }
}
