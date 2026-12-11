/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Date;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobTriggerSyncReconcilerTest {

    @Test
    void reconcileRequestsOnlyTheBoundedCandidateIds() {
        JobTriggerSyncRepository repository = mock(JobTriggerSyncRepository.class);
        JobTriggerSyncCoordinator coordinator = mock(JobTriggerSyncCoordinator.class);
        JobTriggerSyncProperties properties = new JobTriggerSyncProperties();
        properties.setReconcileDelay(Duration.ofSeconds(10));
        properties.setClaimTimeout(Duration.ofSeconds(20));
        properties.setBatchSize(2);
        when(repository.findCandidateIds(any(Date.class), any(Date.class), eq(2)))
                .thenReturn(List.of(4L, 5L));
        JobTriggerSyncReconciler reconciler = new JobTriggerSyncReconciler(
                repository, coordinator, properties);

        reconciler.reconcile();

        verify(coordinator).request(4L);
        verify(coordinator).request(5L);
    }
}
