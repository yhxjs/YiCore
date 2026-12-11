/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.engine.domain.po.YcExecLog;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ExecutionRouteContractTest {

    @Test
    void engineHttpSurfaceOnlyExposesDebugExecution() {
        assertEquals(
                Set.of("/api/engine/execute/debug"),
                postRoutes(YcExecuteController.class));
    }

    @Test
    void webhookUsesDedicatedRequestWithoutCallerControlledUrl() throws Exception {
        Class<?> requestType = Class.forName(
                "com.yicore.engine.interaction.web.YcWebhookExecuteRequest");
        Set<String> fields = Arrays.stream(requestType.getDeclaredFields())
                .map(Field::getName)
                .collect(Collectors.toSet());

        assertEquals(Set.of(
                "chainName", "params", "async", "callbackPath", "idempotencyKey"), fields);
        assertFalse(fields.contains("callbackUrl"));

        Method trigger = Arrays.stream(YcWebhookController.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(PostMapping.class))
                .findFirst()
                .orElseThrow();
        assertEquals(requestType, trigger.getParameterTypes()[0]);
    }

    @Test
    void executionLogDoesNotRetainCallerControlledCallbackUrl() {
        Set<String> fields = Arrays.stream(YcExecLog.class.getDeclaredFields())
                .map(Field::getName)
                .collect(Collectors.toSet());

        assertFalse(fields.contains("callbackUrl"));
    }

    private static Set<String> postRoutes(Class<?> controllerType) {
        String base = controllerType.getAnnotation(RequestMapping.class).value()[0];
        return Arrays.stream(controllerType.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(PostMapping.class))
                .map(method -> {
                    String[] paths = method.getAnnotation(PostMapping.class).value();
                    return base + (paths.length == 0 ? "" : paths[0]);
                })
                .collect(Collectors.toSet());
    }
}
