/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import com.yicore.common.exception.BizException;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.job.ExecutionJobOperationService;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryOperationService;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class OperationalAuthorizationTest {
    @org.junit.jupiter.api.BeforeEach void tenantIdentity() {
        var actor = new com.yicore.common.security.LoginUser(); actor.setUserId(1L); actor.setTenantId(1L); actor.setSuperAdmin(true);
        com.yicore.common.security.SecurityContext.set(actor);
    }
    @org.junit.jupiter.api.AfterEach void clearTenantIdentity() { com.yicore.common.security.SecurityContext.clear(); }

    @Test
    void unauthorizedJobCannotBeCancelledOrRequeued() {
        var access = mock(ResourceAccessService.class);
        var mapper = mock(YcExecutionJobMapper.class);
        var job = new YcExecutionJob(); job.setTenantId(1L); job.setChainName("private"); job.setStatus("QUEUED");
        when(mapper.selectByExecId(42L)).thenReturn(job);
        when(mapper.lockAdmission()).thenReturn(1);
        doThrow(new BizException(403, "禁止访问")).when(access)
                .requireByCode(ResourceAccessService.Type.FLOW, "private", "job:manage");
        var service = new ExecutionJobOperationService(mapper, new ExecutionProperties(), access);
        assertEquals(403, assertThrows(BizException.class, () -> service.cancel(42L)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> service.requeueDeadLetter(42L)).getCode());
        verify(mapper, never()).cancelQueued(anyLong(), any());
        verify(mapper, never()).requeueDeadLetter(anyLong(), anyInt(), any());
    }

    @Test
    void unauthorizedCallbackCannotBeReadOrRedriven() {
        var access = mock(ResourceAccessService.class);
        var mapper = mock(YcCallbackDeliveryMapper.class);
        var delivery = new YcCallbackDelivery(); delivery.setExecId(42L); delivery.setStatus("DEAD_LETTER");
        when(mapper.selectByDeliveryId(43L)).thenReturn(delivery);
        doThrow(new BizException(403, "禁止访问")).when(access).requireExecution(eq(42L), anyString());
        var service = new CallbackDeliveryOperationService(mapper, new ExecutionProperties(), access);
        assertEquals(403, assertThrows(BizException.class, () -> service.queryByExecution(42L)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> service.redrive(43L)).getCode());
        verify(mapper, never()).selectByExecution(anyLong(), anyString());
        verify(mapper, never()).redriveDeadLetter(anyLong(), anyInt(), any());
    }
}
