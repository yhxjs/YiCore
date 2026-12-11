/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.engine.domain.po.YcJobTrigger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExecutionAdmissionSchedulingTest {
    @Test
    void callbackWithOldNameExecutesOnlyItsOriginalPersistentTrigger() {
        var original = new YcJobTrigger(); original.setId(101L); original.setJobKey("B");
        original.setChainCode("original-flow"); original.setExecutionUserId(9L);
        var access = mock(ResourceAccessService.class);
        when(access.allowsUser(9L, ResourceAccessService.Type.FLOW, 7L, "flow:execute")).thenReturn(true);
        var jdbc = mock(JdbcTemplate.class, call -> {
            if (call.getMethod().getName().equals("query")) {
                assertTrue(call.<String>getArgument(0).contains("WHERE j.id = ?"));
                assertEquals(101L, call.<Long>getArgument(2));
                return List.of(original);
            }
            if (call.getMethod().getName().equals("queryForList")) return List.of(7L);
            return RETURNS_DEFAULTS.answer(call);
        });
        var request = new JobTriggerSpec(); request.setTriggerId(101L); request.setJobKey("A");
        var service = new ExecutionAdmission(jdbc, access, mock(TenantExecutionLeases.class));
        assertEquals("original-flow", service.scheduled(request).getChainCode());
    }

    @Test
    void callbackWithoutPersistentTriggerIdIsRejected() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new ExecutionAdmission(jdbc, mock(ResourceAccessService.class), mock(TenantExecutionLeases.class));
        var request = new JobTriggerSpec(); request.setJobKey("reused");
        assertEquals(403, assertThrows(BizException.class, () -> service.scheduled(request)).getCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    void consumerGrantAuditBelongsToTheConsumersTenant() {
        var actor = new com.yicore.common.security.LoginUser(); actor.setUserId(1L);
        actor.setUserName("operator"); actor.setTenantId(1L); actor.setSuperAdmin(true);
        com.yicore.common.security.SecurityContext.set(actor);
        try {
            var access = mock(ResourceAccessService.class);
            when(access.tenantId(ResourceAccessService.Type.CONSUMER, 7L)).thenReturn(2L);
            var auditTenant = new java.util.concurrent.atomic.AtomicReference<Object>();
            var jdbc = mock(JdbcTemplate.class, call -> {
                if (call.getMethod().getName().equals("queryForList")) {
                    return call.<String>getArgument(0).contains("SELECT environment_code")
                            ? List.of("production") : List.of();
                }
                if (call.getMethod().getName().equals("update")) {
                    var args = call.getArguments(); auditTenant.set(args[args.length - 1]); return 1;
                }
                return RETURNS_DEFAULTS.answer(call);
            });
            new ExecutionAdmission(jdbc, access, mock(TenantExecutionLeases.class)).saveConsumerFlows(7L, List.of());
            assertEquals(2L, auditTenant.get());
        } finally { com.yicore.common.security.SecurityContext.clear(); }
    }
}
