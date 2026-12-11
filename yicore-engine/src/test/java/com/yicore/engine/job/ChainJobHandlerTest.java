/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.yicore.common.job.JobTriggerSpec;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.service.YcExecuteService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ChainJobHandlerTest {
    @Mock private YcExecuteService ycExecuteService;
    @Mock private com.yicore.engine.security.ExecutionAdmission admission;
    private ChainJobHandler handler;

    @BeforeEach void setUp() { handler = new ChainJobHandler(ycExecuteService, admission, new ObjectMapper()); }

    private com.yicore.engine.domain.po.YcJobTrigger saved(String params) {
        var saved = new com.yicore.engine.domain.po.YcJobTrigger();
        saved.setChainCode("registered-flow"); saved.setParamsJson(params); saved.setExecutionUserId(42L);
        return saved;
    }

    @Test void usesSavedTargetParametersAndExecutionIdentity() {
        var spec = new JobTriggerSpec(); spec.setJobKey("job"); spec.setChainCode("forged-flow"); spec.setParamsJson("{\"a\":999}");
        when(admission.scheduled(spec)).thenReturn(saved("{\"a\":1}"));
        handler.execute(spec);
        var request = ArgumentCaptor.forClass(YcDebugRequest.class);
        var options = ArgumentCaptor.forClass(com.yicore.engine.domain.dto.YcExecuteOptions.class);
        verify(ycExecuteService).execute(request.capture(), options.capture());
        assertEquals("registered-flow", request.getValue().getChainName());
        assertEquals(1, request.getValue().getParams().get("a"));
        assertEquals(42L, options.getValue().getExecutionUserId());
        assertEquals("job", options.getValue().getExecuteMode());
    }

    @Test void rejectsUnregisteredOrUnauthorizedJob() {
        var spec = new JobTriggerSpec(); spec.setJobKey("missing");
        var failure = new com.yicore.common.exception.BizException(403, "任务不可执行");
        when(admission.scheduled(spec)).thenThrow(failure);
        assertSame(failure, assertThrows(RuntimeException.class, () -> handler.execute(spec)));
        verifyNoInteractions(ycExecuteService);
    }

    @Test void rejectsMissingTargetWithoutExecuting() {
        var spec = new JobTriggerSpec(); spec.setJobKey("missing-target");
        var saved = saved("{}"); saved.setChainCode(null);
        when(admission.scheduled(spec)).thenReturn(saved);
        assertEquals(EngineErrorCode.INVALID_REQUEST, assertThrows(EnginePlatformException.class, () -> handler.execute(spec)).code());
        verifyNoInteractions(ycExecuteService);
    }

    @Test void rejectsNullSpecWithoutExecuting() {
        assertEquals(EngineErrorCode.INVALID_REQUEST, assertThrows(EnginePlatformException.class, () -> handler.execute(null)).code());
        verifyNoInteractions(admission, ycExecuteService);
    }

    @Test void propagatesExecutionFailure() {
        var spec = new JobTriggerSpec(); spec.setJobKey("failure");
        when(admission.scheduled(spec)).thenReturn(saved("{}"));
        var failure = new RuntimeException("YC-RUNTIME-TIMEOUT: deadline exceeded");
        doThrow(failure).when(ycExecuteService).execute(any(YcDebugRequest.class), any(com.yicore.engine.domain.dto.YcExecuteOptions.class));
        assertSame(failure, assertThrows(RuntimeException.class, () -> handler.execute(spec)));
    }

    @Test void rejectsMalformedAndNonObjectSavedParameters() {
        var spec = new JobTriggerSpec(); spec.setJobKey("bad-params");
        for (String params : new String[]{"{broken", "[1,2]", "null"}) {
            when(admission.scheduled(spec)).thenReturn(saved(params));
            assertEquals(EngineErrorCode.VALIDATION_FAILED, assertThrows(EnginePlatformException.class, () -> handler.execute(spec)).code());
        }
        verifyNoInteractions(ycExecuteService);
    }
}
