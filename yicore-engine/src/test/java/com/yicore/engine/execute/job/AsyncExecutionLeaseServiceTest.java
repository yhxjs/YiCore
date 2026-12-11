/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

class AsyncExecutionLeaseServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-05T02:00:00Z");
    private static final Instant LEASE_UNTIL = NOW.plusSeconds(60);

    private final YcExecutionJobMapper mapper = mock(YcExecutionJobMapper.class);
    private final AsyncExecutionRecoveryService recovery = mock(AsyncExecutionRecoveryService.class);
    private final AsyncExecutionLeaseService leases = new AsyncExecutionLeaseService(mapper, recovery);

    @Test
    void claimLocksThenMarksOneDueJob() {
        YcExecutionJob queued = queuedJob();
        when(mapper.selectNextDueForUpdate(NOW)).thenReturn(queued);
        when(mapper.markClaimed(eq(42L), anyString(), eq(LEASE_UNTIL), eq(NOW))).thenReturn(1);

        YcExecutionJob claimed = leases.claimNext("worker-a", NOW, LEASE_UNTIL);

        assertEquals(ExecutionJobStatus.RUNNING.name(), claimed.getStatus());
        assertEquals(1, claimed.getAttemptCount());
        assertTrue(claimed.getLeaseOwner().startsWith("worker-a:"));
        verify(mapper).markClaimed(42L, claimed.getLeaseOwner(), LEASE_UNTIL, NOW);
        assertEquals(LEASE_UNTIL, claimed.getLeaseUntil());
    }

    @Test
    void eachClaimForTheSameInstanceGetsADifferentBoundedIdentity() {
        String instanceId = "w".repeat(255);
        when(mapper.selectNextDueForUpdate(NOW)).thenAnswer(ignored -> queuedJob());
        when(mapper.markClaimed(eq(42L), anyString(), eq(LEASE_UNTIL), eq(NOW))).thenReturn(1);

        YcExecutionJob first = leases.claimNext(instanceId, NOW, LEASE_UNTIL);
        YcExecutionJob reclaimed = leases.claimNext(instanceId, NOW, LEASE_UNTIL);

        assertNotEquals(first.getLeaseOwner(), reclaimed.getLeaseOwner());
        assertTrue(first.getLeaseOwner().length() <= 192);
        assertTrue(reclaimed.getLeaseOwner().length() <= 192);
    }

    @Test
    void lostClaimReturnsNoWork() {
        when(mapper.selectNextDueForUpdate(NOW)).thenReturn(queuedJob());
        when(mapper.markClaimed(eq(42L), anyString(), eq(LEASE_UNTIL), eq(NOW))).thenReturn(0);

        assertNull(leases.claimNext("worker-a", NOW, LEASE_UNTIL));
    }

    @Test
    void recoveryUsesDatabaseGuardedExpiredLeaseUpdate() {
        when(mapper.recoverExpired(NOW, "worker lease expired")).thenReturn(2);

        assertEquals(new AsyncExecutionLeaseService.RecoverySummary(2, 0, 0, 0), leases.recoverExpired(NOW));
        verify(mapper).recoverExpired(NOW, "worker lease expired");
    }

    @Test
    void rejectedClaimIsRequeuedWithoutConsumingAttempt() {
        when(mapper.requeueRejectedClaim(
                42L, "worker-a", NOW, "WORKER",
                "LOCAL_EXECUTOR_REJECTED", "local executor rejected"))
                .thenReturn(1);

        assertTrue(leases.requeueRejectedClaim(
                42L, "worker-a", NOW, ExecutionJobFailureStage.WORKER,
                "LOCAL_EXECUTOR_REJECTED", "local executor rejected"));

        verify(mapper).requeueRejectedClaim(
                42L, "worker-a", NOW, "WORKER",
                "LOCAL_EXECUTOR_REJECTED", "local executor rejected");
    }

    private static YcExecutionJob queuedJob() {
        YcExecutionJob job = new YcExecutionJob(); job.setTenantId(1L);
        job.setExecId(42L);
        job.setTraceId("trace-42");
        job.setStatus(ExecutionJobStatus.QUEUED.name());
        job.setAttemptCount(0);
        job.setMaxAttempts(3);
        job.setNextAttemptAt(NOW);
        return job;
    }
}
