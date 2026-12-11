/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class TraceWorkspacePropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void defaultsSlowThresholdToFiveThousandMilliseconds() {
        contextRunner.run(context -> {
            TraceWorkspaceProperties properties = context.getBean(TraceWorkspaceProperties.class);

            assertEquals(5000L, properties.getSlowThresholdMs());
        });
    }

    @Test
    void rejectsNonPositiveSlowThreshold() {
        contextRunner.withPropertyValues("yicore.trace.slow-threshold-ms=0")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TraceWorkspaceProperties.class)
    static class PropertiesConfiguration {
    }
}
