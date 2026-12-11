/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class YicoreBootstrapConfigSecurityTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(YicoreBootstrapConfig.class);

    @Test
    void productionModeRejectsMissingSecureCookieConfiguration() {
        runner.withPropertyValues("yicore.deployment.mode=production")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasRootCauseMessage(
                                "生产部署必须启用 yicore.security.cookie-secure=true；"
                                        + "请设置 YICORE_COOKIE_SECURE=true 后再启动"));
    }

    @Test
    void productionModeRejectsInsecureCookie() {
        runner.withPropertyValues("yicore.deployment.mode=production",
                        "yicore.security.cookie-secure=false")
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"production", " PRODUCTION "})
    void productionModeAcceptsSecureCookie(String mode) {
        runner.withPropertyValues("yicore.deployment.mode=" + mode,
                        "yicore.security.cookie-secure=true")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void developmentDefaultsKeepLocalHttpAvailable() {
        runner.run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "staging", "prod"})
    void invalidDeploymentModeIsRejected(String mode) {
        runner.withPropertyValues("yicore.deployment.mode=" + mode)
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().isInstanceOf(IllegalStateException.class));
    }
}
