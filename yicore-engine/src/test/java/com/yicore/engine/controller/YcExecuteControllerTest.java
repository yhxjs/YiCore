/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.service.YcExecuteService;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class YcExecuteControllerTest {
    @Test
    void acceptsOptionalCorrelationIdsAndRejectsUnsafeValues() throws Exception {
        ObjectMapper json = new ObjectMapper();
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(json.readValue("{\"chainName\":\"orders\"}",
                    YcDebugRequest.class)).isEmpty());
            assertTrue(validator.validate(json.readValue(
                    "{\"chainName\":\"orders\",\"traceId\":\"0123456789abcdef0123456789abcdef\"}",
                    YcDebugRequest.class)).isEmpty());
            for (String invalid : new String[]{"short", "", "../untrusted", "A".repeat(32)}) {
                assertFalse(validator.validate(json.readValue(
                        "{\"chainName\":\"orders\",\"traceId\":\"" + invalid + "\"}",
                        YcDebugRequest.class)).isEmpty(), invalid);
            }
        }
    }

    @Test
    void debugFiltersEachStepByItsOwnFlowInsteadOfTheRootFlow() {
        var execution = mock(YcExecuteService.class);
        var access = mock(ResourceAccessService.class);
        when(access.allowsByCode(ResourceAccessService.Type.FLOW, "root", "trace:internal:read")).thenReturn(true);
        when(access.allowsImplementationStep(any(), any())).thenReturn(true);
        var visible = step("root");
        var result = new YcDebugResultVO();
        result.setSteps(List.of(visible, step(null), step(""), step("private")));
        when(execution.debug(any())).thenReturn(result);
        var request = new YcDebugRequest();
        request.setChainName("root");

        var response = new YcExecuteController(execution, access).debug(request);

        assertEquals(List.of(visible), response.getData().getSteps());
    }

    private static YcExecStepVO step(String code) {
        var step = new YcExecStepVO();
        step.setChainCode(code);
        step.setChainVersion("1");
        return step;
    }
}
