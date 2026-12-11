/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.config;

import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.job.AsyncExecutionWorker;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryWorker;
import com.yicore.engine.retention.ArchivePartitionMaintenanceWorker;
import com.yicore.engine.retention.DataArchiveWorker;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineSchedulingConfigurationTest {

    @Test
    void archiveUsesAnIndependentSchedulerWithoutBlockingDefaultTasks() throws Exception {
        Scheduled archiveSchedule = DataArchiveWorker.class
                .getMethod("archiveExpiredData")
                .getAnnotation(Scheduled.class);
        assertEquals("ycArchiveTaskScheduler", archiveSchedule.scheduler());

        ThreadPoolTaskScheduler defaultScheduler = scheduler("taskScheduler",
                ExecutionProperties.class);
        ThreadPoolTaskScheduler archiveScheduler = scheduler("archiveTaskScheduler");
        defaultScheduler.initialize();
        archiveScheduler.initialize();
        CountDownLatch archiveStarted = new CountDownLatch(1);
        CountDownLatch releaseArchive = new CountDownLatch(1);
        CountDownLatch defaultTaskRan = new CountDownLatch(1);
        try {
            assertTrue(defaultScheduler.getScheduledThreadPoolExecutor().getCorePoolSize() >= 3);
            assertEquals(1,
                    archiveScheduler.getScheduledThreadPoolExecutor().getCorePoolSize());
            archiveScheduler.execute(() -> {
                archiveStarted.countDown();
                try {
                    releaseArchive.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(archiveStarted.await(1, TimeUnit.SECONDS));

            defaultScheduler.execute(defaultTaskRan::countDown);

            assertTrue(defaultTaskRan.await(1, TimeUnit.SECONDS));
        } finally {
            releaseArchive.countDown();
            archiveScheduler.shutdown();
            defaultScheduler.shutdown();
        }
    }

    @Test
    void heartbeatRunsOnDedicatedExecutorNotOnSharedScheduler() throws Exception {
        Scheduled asyncHeartbeat = AsyncExecutionWorker.class
                .getMethod("renewLeases")
                .getAnnotation(Scheduled.class);
        Scheduled callbackHeartbeat = CallbackDeliveryWorker.class
                .getMethod("renewLeases")
                .getAnnotation(Scheduled.class);
        Scheduled partitionSchedule = ArchivePartitionMaintenanceWorker.class
                .getMethod("maintainPartitions")
                .getAnnotation(Scheduled.class);

        assertNull(asyncHeartbeat, "async heartbeat must leave the shared scheduler");
        assertNull(callbackHeartbeat, "callback heartbeat must leave the shared scheduler");
        assertEquals("ycArchiveTaskScheduler", partitionSchedule.scheduler());
        assertEquals("${yicore.data-retention.partition-cron:0 0 3 2 * *}",
                partitionSchedule.cron());
    }

    private static ThreadPoolTaskScheduler scheduler(
            String methodName, Class<?>... parameterTypes) throws Exception {
        Method method = EngineAutoConfiguration.class.getMethod(methodName, parameterTypes);
        return (ThreadPoolTaskScheduler) (parameterTypes.length == 0
                ? method.invoke(new EngineAutoConfiguration())
                : method.invoke(new EngineAutoConfiguration(), new ExecutionProperties()));
    }
}
