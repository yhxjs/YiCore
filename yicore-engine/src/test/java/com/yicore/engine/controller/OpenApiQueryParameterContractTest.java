/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.engine.domain.dto.YcMetricsQueryDTO;
import com.yicore.engine.domain.dto.YcScriptQueryDTO;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.interaction.config.InteractionConfigController;
import com.yicore.engine.interaction.config.InteractionConsumerQuery;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;
import org.junit.jupiter.api.Test;
import org.springdoc.core.annotations.ParameterObject;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiQueryParameterContractTest {

    @Test
    void queryDtosAreExpandedIntoTheirRealHttpParameters() throws Exception {
        assertParameterObject(YcScriptController.class, "list", YcScriptQueryDTO.class);
        assertParameterObject(YcTraceController.class, "list", YcTraceQueryDTO.class);
        assertParameterObject(YcTraceController.class, "summary", YcTraceSummaryQueryDTO.class);
        assertParameterObject(YcMetricsController.class, "overview", YcMetricsQueryDTO.class);
        assertParameterObject(YcMetricsController.class, "trend", YcMetricsQueryDTO.class);
        assertParameterObject(YcMetricsController.class, "chainTop", YcMetricsQueryDTO.class);
        assertParameterObject(YcMetricsController.class, "nodeTop", YcMetricsQueryDTO.class);
        assertParameterObject(
                InteractionConfigController.class,
                "listConsumers",
                InteractionConsumerQuery.class);
    }

    @Test
    void encryptedWebhookBodyIsNotExposedAsSyntheticQueryParameter() throws Exception {
        Method method = YcWebhookController.class.getDeclaredMethod(
                "trigger", YcWebhookExecuteRequest.class, WebhookRequestContext.class);
        io.swagger.v3.oas.annotations.Parameter parameter = method.getParameters()[0]
                .getAnnotation(io.swagger.v3.oas.annotations.Parameter.class);

        assertNotNull(parameter);
        assertTrue(parameter.hidden());
    }

    private static void assertParameterObject(
            Class<?> controllerType, String methodName, Class<?> queryType) throws Exception {
        Method method = controllerType.getDeclaredMethod(methodName, queryType);
        assertTrue(method.getParameters()[0].isAnnotationPresent(ParameterObject.class),
                () -> controllerType.getSimpleName() + "." + methodName
                        + " must expose " + queryType.getSimpleName() + " fields as query parameters");
    }
}
