/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import com.yicore.common.job.JobHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class XxlJobAdminPropertiesTest {

    private static final String[] VALID_XXL_PROPERTIES = {
            "yicore.job.provider=xxl",
            "yicore.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin",
            "yicore.job.xxl.access-token=unit-test-executor-token",
            "yicore.job.xxl.admin-username=operator",
            "yicore.job.xxl.admin-password=strong-password",
            "yicore.job.xxl.job-group=1",
            "yicore.job.xxl.port=9999",
            "yicore.job.xxl.connect-timeout-ms=5000",
            "yicore.job.xxl.read-timeout-ms=15000"
    };

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(YicoreXxlJobAutoConfiguration.class))
            .withBean(JobHandler.class, () -> spec -> { })
            .withBean(XxlJobSpringExecutor.class, () -> mock(XxlJobSpringExecutor.class));

    @Test
    void providerNoneStartsWithoutXxlPropertiesBean() {
        contextRunner.withPropertyValues("yicore.job.provider=none")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(XxlJobAdminProperties.class);
                });
    }

    @Test
    void validXxlConfigurationStartsAndRegistersProperties() {
        contextRunner.withPropertyValues(VALID_XXL_PROPERTIES)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(XxlJobAdminProperties.class);
                });
    }

    @Test
    void blankAccessTokenFailsStartupAndNamesTheProperty() {
        // provider=xxl + 空 accessToken：执行器 9999 端口无令牌裸奔，绑定阶段必须 fail-fast
        contextRunner.withPropertyValues(VALID_XXL_PROPERTIES)
                .withPropertyValues("yicore.job.xxl.access-token=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(findCause(context.getStartupFailure(), BindValidationException.class))
                            .isNotNull();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("yicore.job.xxl.access-token");
                });
    }

    @Test
    void providerOtherThanXxlDoesNotAssembleXxlBeans() {
        contextRunner.withPropertyValues("yicore.job.provider=local")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(XxlJobAdminProperties.class);
                    assertThat(context).doesNotHaveBean(XxlJobAdminClient.class);
                });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidConfigurations")
    void invalidXxlConfigurationFailsDuringBinding(String description, String[] overrides) {
        contextRunner.withPropertyValues(VALID_XXL_PROPERTIES)
                .withPropertyValues(overrides)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(findCause(context.getStartupFailure(), BindValidationException.class))
                            .as(description)
                            .isNotNull();
                });
    }

    private static Stream<Arguments> invalidConfigurations() {
        return Stream.of(
                Arguments.of("blank admin credentials", new String[]{
                        "yicore.job.xxl.admin-username=",
                        "yicore.job.xxl.admin-password="
                }),
                Arguments.of("known weak admin credentials", new String[]{
                        "yicore.job.xxl.admin-username=admin",
                        "yicore.job.xxl.admin-password=123456"
                }),
                Arguments.of("non-http admin URI", new String[]{
                        "yicore.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin,ftp://127.0.0.1/xxl-job-admin"
                }),
                Arguments.of("negative connect timeout", new String[]{
                        "yicore.job.xxl.connect-timeout-ms=-1"
                }),
                Arguments.of("log retention below XXL cleanup minimum", new String[]{
                        "yicore.job.xxl.log-retention-days=2"
                }),
                Arguments.of("zero job group", new String[]{
                        "yicore.job.xxl.job-group=0"
                }),
                Arguments.of("executor port above 65535", new String[]{
                        "yicore.job.xxl.port=65536"
                })
        );
    }

    private static <T extends Throwable> T findCause(Throwable failure, Class<T> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }
}
