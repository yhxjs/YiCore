/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.config;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.DefaultPublishedChainExecutionFacade;
import com.yicore.engine.execute.DisabledPublishedChainExecutionFacade;
import com.yicore.engine.execute.PublishedChainExecutionFacade;
import com.yicore.engine.service.ComponentTryRunService;
import com.yicore.engine.service.impl.ComponentTryRunServiceImpl;
import com.yicore.engine.service.impl.DisabledComponentTryRunService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeDisabledExecutionTest {

    @Test
    void disabledRuntimeInstallsStableUnavailableExecutionServices() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "runtime-disabled",
                    Map.of("yicore.runtime.enabled", "false")));
            context.register(
                    DefaultPublishedChainExecutionFacade.class,
                    DisabledPublishedChainExecutionFacade.class,
                    ComponentTryRunServiceImpl.class,
                    DisabledComponentTryRunService.class);
            context.refresh();

            PublishedChainExecutionFacade facade =
                    context.getBean(PublishedChainExecutionFacade.class);
            ComponentTryRunService componentTryRun =
                    context.getBean(ComponentTryRunService.class);
            assertThat(facade).isInstanceOf(DisabledPublishedChainExecutionFacade.class);
            assertThat(componentTryRun).isInstanceOf(DisabledComponentTryRunService.class);
            assertUnavailable(() -> facade.execute("orders", Map.of(), null));
            assertUnavailable(() -> componentTryRun.tryRun(null));
        }
    }

    private static void assertUnavailable(Runnable operation) {
        assertThatThrownBy(operation::run)
                .isInstanceOfSatisfying(EnginePlatformException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(EngineErrorCode.REGISTRY_UNAVAILABLE);
                    assertThat(failure.getMessage()).isEqualTo("Runtime execution is disabled");
                });
    }
}
