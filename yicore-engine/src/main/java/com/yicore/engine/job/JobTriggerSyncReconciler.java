/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Date;

@Component
@RequiredArgsConstructor
public class JobTriggerSyncReconciler {

    private static final Logger log = LoggerFactory.getLogger(JobTriggerSyncReconciler.class);

    private final JobTriggerSyncRepository repository;
    private final JobTriggerSyncCoordinator coordinator;
    private final JobTriggerSyncProperties properties;

    @Scheduled(fixedDelayString = "${yicore.job.sync.reconcile-delay:30s}")
    public void reconcile() {
        Date now = new Date();
        Date retryBefore = new Date(
                now.getTime() - properties.getReconcileDelay().toMillis());
        Date staleBefore = new Date(
                now.getTime() - properties.getClaimTimeout().toMillis());
        for (Long id : repository.findCandidateIds(
                retryBefore, staleBefore, properties.getBatchSize())) {
            try {
                coordinator.request(id);
            } catch (RuntimeException failure) {
                log.warn("调度同步对账请求失败 id={}: {}", id, failure.getMessage(), failure);
            }
        }
    }
}
