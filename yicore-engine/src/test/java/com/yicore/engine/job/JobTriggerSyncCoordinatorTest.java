/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobSyncResult;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.JobScheduler;
import com.yicore.engine.domain.po.YcJobTrigger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobTriggerSyncCoordinatorTest {

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void requestDefersSynchronizationUntilCommit() {
        JobTriggerSyncCoordinator coordinator = coordinatorSpy();
        TransactionSynchronizationManager.initSynchronization();

        coordinator.request(10L);

        verify(coordinator, never()).synchronizeNow(10L);
        for (TransactionSynchronization synchronization
                : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
        verify(coordinator).synchronizeNow(10L);
    }

    @Test
    void requestDoesNotSynchronizeAfterRollback() {
        JobTriggerSyncCoordinator coordinator = coordinatorSpy();
        TransactionSynchronizationManager.initSynchronization();

        coordinator.request(11L);
        for (TransactionSynchronization synchronization
                : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }

        verify(coordinator, never()).synchronizeNow(11L);
    }

    @Test
    void requestSynchronizesImmediatelyWithoutTransaction() {
        JobTriggerSyncCoordinator coordinator = coordinatorSpy();

        coordinator.request(12L);

        verify(coordinator).synchronizeNow(12L);
    }

    @Test
    void synchronizeNowAppliesLocalDesiredStateWithoutSyncStateWrite() {
        JobTriggerSyncRepository repository = mock(JobTriggerSyncRepository.class);
        JobScheduler scheduler = mock(JobScheduler.class);
        YcJobTrigger row = activeRow(13L, "local");
        when(repository.findByIdForUpdate(13L)).thenReturn(row);
        when(scheduler.provider()).thenReturn(JobProvider.LOCAL);
        when(scheduler.update(any(JobTriggerSpec.class))).thenReturn(JobSyncResult.synced(null));
        JobTriggerSyncCoordinator coordinator = new JobTriggerSyncCoordinator(
                repository, scheduler, transactionManager(), new JobTriggerSyncProperties());

        coordinator.synchronizeNow(13L);

        verify(scheduler).update(any(JobTriggerSpec.class));
        verify(repository, never()).complete(anyLong(), any(), any(Date.class));
        verify(repository, never()).fail(anyLong(), any(), any(), any(Date.class));
    }

    @Test
    void synchronizeNowClaimsXxlAndPersistsResult() {
        JobTriggerSyncRepository repository = mock(JobTriggerSyncRepository.class);
        JobScheduler scheduler = mock(JobScheduler.class);
        YcJobTrigger row = activeRow(14L, "xxl");
        when(repository.findByIdForUpdate(14L)).thenReturn(row);
        when(repository.claim(eq(14L), any(Date.class), any(Date.class), any(Date.class)))
                .thenReturn(row);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        when(scheduler.update(any(JobTriggerSpec.class)))
                .thenReturn(JobSyncResult.synced(42L));
        JobTriggerSyncCoordinator coordinator = new JobTriggerSyncCoordinator(
                repository, scheduler, transactionManager(), new JobTriggerSyncProperties());

        coordinator.synchronizeNow(14L);

        verify(scheduler).update(any(JobTriggerSpec.class));
        verify(repository).complete(eq(14L), any(JobSyncResult.class), any(Date.class));
    }

    @Test
    void syncPropertiesUseBoundedDefaults() {
        JobTriggerSyncProperties properties = new JobTriggerSyncProperties();

        assertEquals(Duration.ofSeconds(30), properties.getReconcileDelay());
        assertEquals(Duration.ofSeconds(60), properties.getClaimTimeout());
        assertEquals(100, properties.getBatchSize());
    }

    @Test
    void deletedXxlTriggerRetainsItsIdentityWhenExternalIdWasNotWrittenBack() {
        var repository = mock(JobTriggerSyncRepository.class);
        var scheduler = mock(JobScheduler.class);
        var row = activeRow(101L, "xxl"); row.setDelFlag(1); row.setJobKey("A__del_101");
        when(repository.findByIdForUpdate(101L)).thenReturn(row);
        when(repository.claim(eq(101L), any(), any(), any())).thenReturn(row);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        var coordinator = new JobTriggerSyncCoordinator(repository, scheduler, transactionManager(), new JobTriggerSyncProperties());
        coordinator.synchronizeNow(101L);
        verify(scheduler).remove(org.mockito.ArgumentMatchers.argThat((JobTriggerSpec spec) ->
                Long.valueOf(101L).equals(spec.getTriggerId()) && spec.getXxlJobId() == null));
    }

    private static JobTriggerSyncCoordinator coordinatorSpy() {
        JobTriggerSyncCoordinator coordinator = spy(new JobTriggerSyncCoordinator(
                mock(JobTriggerSyncRepository.class),
                mock(JobScheduler.class),
                transactionManager(),
                new JobTriggerSyncProperties()));
        doNothing().when(coordinator).synchronizeNow(anyLong());
        return coordinator;
    }

    private static YcJobTrigger activeRow(Long id, String provider) {
        YcJobTrigger row = new YcJobTrigger();
        row.setId(id);
        row.setJobKey(provider + "-job");
        row.setChainCode("demo");
        row.setCron("0 * * * * *");
        row.setZoneId("Asia/Shanghai");
        row.setParamsJson("{}");
        row.setPaused(0);
        row.setProvider(provider);
        row.setSyncStatus("xxl".equals(provider) ? "PENDING" : "NONE");
        row.setDelFlag(0);
        return row;
    }

    private static PlatformTransactionManager transactionManager() {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };
    }
}
