/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.web.R;
import com.yicore.engine.authoring.ExecutionLimitsPolicy;
import com.yicore.runtime.ir.ExecutionLimits;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExecutionLimitsPolicyControllerTest {

    @Test
    void returnsCanonicalRuntimeDefaultsAndHardMaximums() throws Exception {
        ExecutionLimitsPolicyController controller = new ExecutionLimitsPolicyController();

        R<ExecutionLimitsPolicy> response = controller.policy();

        assertEquals(R.SUCCESS, response.getCode());
        assertEquals(ExecutionLimits.defaults(), response.getData().defaults());
        assertEquals(ExecutionLimits.hardMax(), response.getData().hardMax());
        assertEquals(Set.of("defaults", "hardMax"), recordFields(ExecutionLimitsPolicy.class));
        assertEquals(Set.of(
                "timeoutMs", "maxIterations", "maxParallelism", "maxDepth",
                "maxNodeExecutions", "maxContextBytes"
        ), recordFields(ExecutionLimits.class));
        assertEquals("/api/engine/authoring",
                ExecutionLimitsPolicyController.class.getAnnotation(RequestMapping.class).value()[0]);
        Method method = ExecutionLimitsPolicyController.class.getMethod("policy");
        assertEquals("/limits-policy", method.getAnnotation(GetMapping.class).value()[0]);
    }

    private static Set<String> recordFields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getName)
                .collect(Collectors.toSet());
    }
}
