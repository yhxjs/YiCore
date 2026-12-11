/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.yicore.common.job.JobScheduler;
import com.yicore.common.job.JobProvider;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.service.YcJobTriggerService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 启动时同步持久化触发器，单个任务失败不阻断启动。 */
@Component
@Order(200)
@RequiredArgsConstructor
public class JobTriggerStartupLoader implements ApplicationRunner {

    public enum LocalLoadStatus {
        PENDING,
        FAILED,
        READY
    }

    private static final Logger log = LoggerFactory.getLogger(JobTriggerStartupLoader.class);

    private final YcJobTriggerService ycJobTriggerService;
    private final JobScheduler jobScheduler;
    private final JobTriggerSyncCoordinator coordinator;
    private final AtomicBoolean localLoadAttempted = new AtomicBoolean(false);
    private final AtomicBoolean localReady = new AtomicBoolean(false);
    private final AtomicInteger localFailures = new AtomicInteger();
    private final AtomicReference<LocalLoadStatus> localStatus =
            new AtomicReference<>(LocalLoadStatus.PENDING);

    @Override
    public void run(ApplicationArguments args) {
        JobProvider configuredProvider;
        try {
            configuredProvider = jobScheduler.provider();
        } catch (RuntimeException failure) {
            log.warn("JobTriggerStartupLoader 无法读取 scheduler provider: {}",
                    failure.getMessage(), failure);
            return;
        }
        if (configuredProvider == JobProvider.LOCAL) {
            localLoadAttempted.set(true);
            loadLocalTriggers();
            return;
        }
        loadNonLocalTriggers(configuredProvider);
    }

    @Scheduled(fixedDelayString = "${yicore.job.local-startup-retry-delay:30s}")
    public void retryLocalLoadIfNeeded() {
        if (!localLoadAttempted.get() || localReady.get()) {
            return;
        }
        try {
            if (jobScheduler.provider() == JobProvider.LOCAL) {
                loadLocalTriggers();
            }
        } catch (RuntimeException failure) {
            markLocalFailure();
            log.warn("Local job 启动装载恢复失败: {}", failure.getMessage(), failure);
        }
    }

    public boolean isLocalReady() {
        return localReady.get();
    }

    public int localFailureCount() {
        return localFailures.get();
    }

    public LocalLoadStatus localLoadStatus() {
        return localStatus.get();
    }

    private synchronized void loadLocalTriggers() {
        List<YcJobTrigger> active;
        try {
            active = ycJobTriggerService.listActiveForSchedule();
        } catch (RuntimeException failure) {
            markLocalFailure();
            log.warn("Local job 启动装载查询失败: {}", failure.getMessage(), failure);
            return;
        }

        int scheduled = 0;
        boolean complete = true;
        for (YcJobTrigger row : active) {
            try {
                JobProvider rowProvider = JobProvider.parse(row.getProvider());
                if (rowProvider != JobProvider.LOCAL) {
                    log.warn("启动装载跳过 provider 不匹配任务 key={} task={} scheduler={}",
                            row.getJobKey(), rowProvider.id(), JobProvider.LOCAL.id());
                    continue;
                }
                if (coordinator.restoreLocal(row.getId())) {
                    scheduled++;
                } else {
                    complete = false;
                }
            } catch (RuntimeException failure) {
                complete = false;
                log.warn("启动装载 local job 失败 key={}: {}",
                        row.getJobKey(), failure.getMessage(), failure);
            }
        }
        if (complete) {
            localReady.set(true);
            localStatus.set(LocalLoadStatus.READY);
            log.info("Local job 启动装载完成: total={} scheduled={}",
                    active.size(), scheduled);
        } else {
            markLocalFailure();
        }
    }

    private void loadNonLocalTriggers(JobProvider configuredProvider) {
        try {
            List<YcJobTrigger> active = ycJobTriggerService.listActiveForSchedule();
            int ok = 0;
            for (YcJobTrigger row : active) {
                try {
                    JobProvider rowProvider = JobProvider.parse(row.getProvider());
                    if (rowProvider != configuredProvider) {
                        log.warn("启动装载跳过 provider 不匹配任务 key={} task={} scheduler={}",
                                row.getJobKey(), rowProvider.id(), configuredProvider.id());
                        continue;
                    }
                    if (rowProvider == JobProvider.NONE) {
                        continue;
                    }
                    if (rowProvider == JobProvider.XXL) {
                        try {
                            ycJobTriggerService.retrySync(row);
                            ok++;
                        } catch (Exception syncEx) {
                            log.warn("启动装载 XXL 同步失败 key={}: {}",
                                    row.getJobKey(), syncEx.getMessage(), syncEx);
                        }
                        continue;
                    }
                } catch (Exception e) {
                    log.warn("启动装载 job 失败 key={}: {}", row.getJobKey(), e.getMessage(), e);
                }
            }
            log.info("JobTriggerStartupLoader 装载完成: total={} scheduled={}", active.size(), ok);
        } catch (Exception e) {
            log.warn("JobTriggerStartupLoader 装载失败: {}", e.getMessage(), e);
        }
    }

    private void markLocalFailure() {
        localReady.set(false);
        localStatus.set(LocalLoadStatus.FAILED);
        localFailures.incrementAndGet();
    }
}
