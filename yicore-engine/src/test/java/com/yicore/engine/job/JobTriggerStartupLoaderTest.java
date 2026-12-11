/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.JobScheduler;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.service.YcJobTriggerService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobTriggerStartupLoaderTest {

    @Test
    void localSchedulerLoadsOnlyLocalRows() {
        YcJobTriggerService service = mock(YcJobTriggerService.class);
        JobTriggerSyncCoordinator coordinator = mock(JobTriggerSyncCoordinator.class);
        when(coordinator.restoreLocal(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        JobScheduler scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.LOCAL);
        when(service.listActiveForSchedule()).thenReturn(List.of(
                row(1L, "local-job", "local"),
                row(2L, "none-job", "none"),
                row(3L, "xxl-job", "xxl")));

        new JobTriggerStartupLoader(service, scheduler, coordinator).run(null);

        verify(coordinator).restoreLocal(1L);
        verify(coordinator, never()).restoreLocal(2L);
        verify(coordinator, never()).restoreLocal(3L);
        verify(scheduler, never()).schedule(any(JobTriggerSpec.class));
    }

    @Test
    void noneSchedulerDoesNotScheduleMatchingNoneRows() {
        YcJobTriggerService service = mock(YcJobTriggerService.class);
        JobTriggerSyncCoordinator coordinator = mock(JobTriggerSyncCoordinator.class);
        when(coordinator.restoreLocal(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        JobScheduler scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.NONE);
        when(service.listActiveForSchedule()).thenReturn(List.of(row(1L, "none-job", "none")));

        new JobTriggerStartupLoader(service, scheduler, coordinator).run(null);

        verify(scheduler, never()).schedule(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void xxlStartupRoutesThroughServiceWithoutDirectSchedulerEffects() {
        YcJobTriggerService service = mock(YcJobTriggerService.class);
        JobTriggerSyncCoordinator coordinator = mock(JobTriggerSyncCoordinator.class);
        when(coordinator.restoreLocal(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        JobScheduler scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        YcJobTrigger row = row(7L, "xxl-job", "xxl");
        row.setXxlJobId(42L);
        when(service.listActiveForSchedule()).thenReturn(List.of(row));

        new JobTriggerStartupLoader(service, scheduler, coordinator).run(null);

        verify(service).retrySync(row);
        verify(scheduler, never()).schedule(
                org.mockito.ArgumentMatchers.any(JobTriggerSpec.class));
        verify(scheduler, never()).update(
                org.mockito.ArgumentMatchers.any(JobTriggerSpec.class));
    }

    @Test
    void localLoadRecoversAfterInitialDatabaseFailure() {
        YcJobTriggerService service = mock(YcJobTriggerService.class);
        JobTriggerSyncCoordinator coordinator = mock(JobTriggerSyncCoordinator.class);
        when(coordinator.restoreLocal(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        JobScheduler scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.LOCAL);
        when(service.listActiveForSchedule())
                .thenThrow(new IllegalStateException("database unavailable"))
                .thenReturn(List.of(row(1L, "local-job", "local")));
        JobTriggerStartupLoader loader = new JobTriggerStartupLoader(service, scheduler, coordinator);

        loader.run(null);

        assertFalse(loader.isLocalReady());
        assertEquals(1, loader.localFailureCount());
        assertEquals(JobTriggerStartupLoader.LocalLoadStatus.FAILED,
                loader.localLoadStatus());
        verify(scheduler, never()).schedule(any(JobTriggerSpec.class));

        loader.retryLocalLoadIfNeeded();

        assertTrue(loader.isLocalReady());
        assertEquals(JobTriggerStartupLoader.LocalLoadStatus.READY,
                loader.localLoadStatus());
        verify(coordinator).restoreLocal(1L);
    }

    @Test
    void localLoadRecoversAfterIndividualScheduleFailure() {
        YcJobTriggerService service = mock(YcJobTriggerService.class);
        JobTriggerSyncCoordinator coordinator = mock(JobTriggerSyncCoordinator.class);
        when(coordinator.restoreLocal(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        JobScheduler scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.LOCAL);
        when(service.listActiveForSchedule())
                .thenReturn(List.of(row(1L, "local-job", "local")));
        when(coordinator.restoreLocal(1L)).thenReturn(false, true);
        JobTriggerStartupLoader loader = new JobTriggerStartupLoader(service, scheduler, coordinator);

        loader.run(null);
        assertFalse(loader.isLocalReady());

        loader.retryLocalLoadIfNeeded();

        assertTrue(loader.isLocalReady());
        assertEquals(1, loader.localFailureCount());
        verify(coordinator, times(2)).restoreLocal(1L);
    }

    private static YcJobTrigger row(Long id, String jobKey, String provider) {
        YcJobTrigger row = new YcJobTrigger();
        row.setId(id);
        row.setJobKey(jobKey);
        row.setProvider(provider);
        row.setChainCode("demo");
        row.setCron("0 * * * * *");
        row.setZoneId("UTC");
        row.setParamsJson("{}");
        row.setPaused(0);
        row.setDelFlag(0);
        return row;
    }
}
