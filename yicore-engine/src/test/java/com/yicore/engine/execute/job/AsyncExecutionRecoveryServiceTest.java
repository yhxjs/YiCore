/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.mapper.YcExecLogMapper;
import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AsyncExecutionRecoveryServiceTest {

    private final YcExecLogMapper logs = mock(YcExecLogMapper.class);
    private final AsyncExecutionRecoveryService recovery =
            new AsyncExecutionRecoveryService(logs);

    @Test
    void missingLogAllowsFirstExecution() {
        when(logs.selectByExecutionIdentity(42L, "trace-42")).thenReturn(null);

        AsyncExecutionRecoveryService.Recovery result =
                recovery.recover(42L, "trace-42");

        assertEquals(AsyncExecutionRecoveryService.RecoveryState.NONE, result.state());
    }

    @Test
    void terminalLogWithoutLosslessCheckpointRequiresReconciliation() {
        YcExecLog log = log(1, "COMPLETE");
        log.setResponseJson("""
                {"status":"SUCCEEDED","output":{"orderId":"O1"},
                 "executionId":"trace-42","chainCode":"orders","chainVersion":"5"}
                """);
        when(logs.selectByExecutionIdentity(42L, "trace-42")).thenReturn(log);

        AsyncExecutionRecoveryService.Recovery result =
                recovery.recover(42L, "trace-42");

        assertEquals(AsyncExecutionRecoveryService.RecoveryState.INDETERMINATE, result.state());
        verify(logs, never()).markUnknownIfUnfinished(42L);
    }

    @Test
    void unfinishedLogBecomesUnknownAndRequiresManualReconciliation() {
        when(logs.selectByExecutionIdentity(42L, "trace-42"))
                .thenReturn(log(null, "RUNNING"));
        when(logs.markUnknownIfUnfinished(42L)).thenReturn(1);

        AsyncExecutionRecoveryService.Recovery result =
                recovery.recover(42L, "trace-42");

        assertEquals(
                AsyncExecutionRecoveryService.RecoveryState.INDETERMINATE,
                result.state());
        verify(logs).markUnknownIfUnfinished(42L);
    }

    @Test
    void identityConflictIsIndeterminateInsteadOfExecutingAgain() {
        YcExecLog conflict = log(null, "RUNNING");
        conflict.setTraceId("different-trace");
        when(logs.selectByExecutionIdentity(42L, "trace-42")).thenReturn(conflict);

        AsyncExecutionRecoveryService.Recovery result =
                recovery.recover(42L, "trace-42");

        assertEquals(
                AsyncExecutionRecoveryService.RecoveryState.INDETERMINATE,
                result.state());
        verify(logs).markUnknownIfUnfinished(42L);
    }

    private static YcExecLog log(Integer success, String traceStatus) {
        YcExecLog log = new YcExecLog(); log.setTenantId(1L);
        log.setId(42L);
        log.setTraceId("trace-42");
        log.setChainName("orders");
        log.setChainVersion("5");
        log.setCompiledHash("hash-5");
        log.setTraceStatus(traceStatus);
        log.setLastEventSequence(7L);
        log.setSuccess(success);
        log.setDurationMs(12L);
        log.setStartTime(new Date());
        log.setEndTime(success == null ? null : new Date());
        return log;
    }
}
