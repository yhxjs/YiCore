/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobScheduler;
import com.yicore.common.job.JobSyncResult;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.service.impl.YcJobTriggerServiceImpl;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

@Component
public class JobTriggerSyncCoordinator {

    private static final Logger log = LoggerFactory.getLogger(JobTriggerSyncCoordinator.class);
    private static final int DELETED = 1;

    private final JobTriggerSyncRepository repository;
    private final JobScheduler scheduler;
    private final JobTriggerSyncProperties properties;
    private final TransactionTemplate transactionTemplate;
    // Process-local plans disappear on restart; pending old identities only matter in this JVM.
    // All access is protected by the scheduler monitor, alongside LOCAL plan changes.
    private final Map<Long, Set<String>> previousLocalKeys = new HashMap<>();

    public JobTriggerSyncCoordinator(
            JobTriggerSyncRepository repository,
            JobScheduler scheduler,
            PlatformTransactionManager transactionManager,
            JobTriggerSyncProperties properties) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void request(Long id) {
        request(id, null);
    }

    /** Remember the previous local identity until the desired-state transaction commits. */
    public void request(Long id, String previousJobKey) {
        if (id == null) {
            return;
        }
        if (previousJobKey != null) {
            synchronized (scheduler) {
                previousLocalKeys.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(previousJobKey);
            }
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            synchronizeRequested(id, previousJobKey);
                        }
                    });
            return;
        }
        synchronizeRequested(id, previousJobKey);
    }

    private void synchronizeRequested(Long id, String previousJobKey) {
        if (previousJobKey == null) {
            synchronizeNow(id);
        } else {
            synchronizeNow(id, previousJobKey);
        }
    }

    public void synchronizeNow(Long id) {
        synchronizeNow(id, null);
    }

    /** Startup must reapply even an already-SYNCED row, using its latest locked state. */
    public boolean restoreLocal(Long id) {
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> synchronizeLocked(id, null)));
    }

    private void synchronizeNow(Long id, String previousJobKey) {
        // Keep the row lock through the bounded scheduler calls and the completion write.
        // A status-only claim cannot fence remote side effects from an older coordinator.
        transactionTemplate.executeWithoutResult(status -> synchronizeLocked(id, previousJobKey));
    }

    private boolean synchronizeLocked(Long id, String previousJobKey) {
        YcJobTrigger persisted = repository.findByIdForUpdate(id);
        if (persisted == null) {
            return true;
        }

        JobProvider provider;
        try {
            provider = JobProvider.parse(persisted.getProvider());
        } catch (IllegalArgumentException unsupported) {
            log.warn("跳过不支持的调度 provider: id={} provider={}", id, persisted.getProvider());
            return false;
        }
        if (provider == JobProvider.NONE) {
            return true;
        }
        if (provider != scheduler.provider()) {
            log.warn("跳过 provider 不匹配的调度同步: id={} task={} scheduler={}",
                    id, provider.id(), scheduler.provider().id());
            return false;
        }

        YcJobTrigger row = persisted;
        if (provider == JobProvider.XXL) {
            Date now = new Date();
            Date retryBefore = new Date(now.getTime() - properties.getReconcileDelay().toMillis());
            Date staleBefore = new Date(now.getTime() - properties.getClaimTimeout().toMillis());
            row = repository.claim(id, retryBefore, staleBefore, now);
            if (row == null) {
                return false;
            }
        }

        if (provider == JobProvider.LOCAL) {
            synchronized (scheduler) {
                if (previousJobKey != null && !previousJobKey.equals(row.getJobKey())) {
                    previousLocalKeys.computeIfAbsent(row.getId(), key -> new LinkedHashSet<>())
                            .add(previousJobKey);
                }
                return applyDesiredState(row, provider);
            }
        } else {
            return applyDesiredState(row, provider);
        }
    }

    private boolean applyDesiredState(YcJobTrigger row, JobProvider provider) {
        try {
            JobSyncResult result;
            if (row.getDelFlag() != null && row.getDelFlag() == DELETED) {
                scheduler.remove(YcJobTriggerServiceImpl.toSpec(row));
                result = JobSyncResult.synced(row.getXxlJobId());
            } else {
                result = scheduler.update(YcJobTriggerServiceImpl.toSpec(row));
            }
            if (provider == JobProvider.XXL) {
                repository.complete(row.getId(), result, new Date());
            } else {
                if (result.isSuccess()) {
                    for (String oldKey : previousLocalKeys.getOrDefault(row.getId(), Set.of())) {
                        if (!oldKey.equals(row.getJobKey())) {
                            YcJobTrigger owner = repository.findActiveByJobKey(oldKey);
                            if (owner == null || owner.getId().equals(row.getId())
                                    || !oldKey.equals(owner.getJobKey())) {
                                JobTriggerSpec previous = YcJobTriggerServiceImpl.toSpec(row);
                                previous.setJobKey(oldKey);
                                scheduler.remove(previous);
                            }
                        }
                    }
                    previousLocalKeys.remove(row.getId());
                }
                repository.completeLocal(row.getId(), result.isSuccess(), result.getMessage(), new Date());
            }
            return result.isSuccess();
        } catch (Exception failure) {
            String detail = StringUtils.defaultIfBlank(
                    failure.getMessage(), failure.getClass().getSimpleName());
            log.warn("调度期望状态同步失败 id={} jobKey={}: {}",
                    row.getId(), row.getJobKey(), detail);
            if (provider == JobProvider.XXL) {
                repository.fail(row.getId(), row.getXxlJobId(), detail, new Date());
            } else {
                repository.completeLocal(row.getId(), false, detail, new Date());
            }
            return false;
        }
    }

}
