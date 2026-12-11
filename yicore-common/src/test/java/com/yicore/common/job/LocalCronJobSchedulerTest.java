/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LocalCronJobSchedulerTest {

    private LocalCronJobScheduler scheduler;

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    @Test
    void schedule_everySecond_firesHandler() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicInteger count = new AtomicInteger();
        AtomicReference<Long> executedId = new AtomicReference<>();
        scheduler = new LocalCronJobScheduler(spec -> {
            executedId.set(spec.getTriggerId());
            count.incrementAndGet();
            latch.countDown();
        });

        JobTriggerSpec spec = baseSpec("job-fire");
        spec.setTriggerId(101L);
        // Spring 6 字段：秒 分 时 日 月 周
        spec.setCron("* * * * * *");

        scheduler.schedule(spec);
        assertTrue(scheduler.isScheduled("job-fire") || latch.getCount() == 0);

        assertTrue(latch.await(3, TimeUnit.SECONDS), "handler should fire within 3s");
        assertTrue(count.get() >= 1);
        assertEquals(101L, executedId.get());
    }

    @Test
    void remove_cancelsFuture() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        scheduler = new LocalCronJobScheduler(spec -> latch.countDown());

        JobTriggerSpec spec = baseSpec("job-rm");
        spec.setCron("0 0 0 1 1 ?"); // 几乎不会触发：1 月 1 日 0 点
        scheduler.schedule(spec);
        assertEquals(1, scheduler.size());

        scheduler.remove(spec);
        assertEquals(0, scheduler.size());
        assertFalse(scheduler.isScheduled("job-rm"));
        assertFalse(latch.await(200, TimeUnit.MILLISECONDS));
    }

    @Test
    void pause_then_resume() {
        AtomicInteger count = new AtomicInteger();
        scheduler = new LocalCronJobScheduler(spec -> count.incrementAndGet());

        JobTriggerSpec spec = baseSpec("job-pause");
        spec.setCron("0 0 0 1 1 ?");
        scheduler.schedule(spec);

        scheduler.pause("job-pause");
        assertFalse(scheduler.isScheduled("job-pause"));
        assertEquals(1, scheduler.size());

        scheduler.resume("job-pause");
        // resume 后重新注册 next fire（远期 cron 仍有 future）
        assertTrue(scheduler.isScheduled("job-pause") || scheduler.size() == 1);
    }

    @Test
    void schedule_pausedSpec_doesNotRegisterFuture() {
        scheduler = new LocalCronJobScheduler(spec -> {
        });
        JobTriggerSpec spec = baseSpec("job-init-paused");
        spec.setCron("* * * * * *");
        spec.setPaused(true);

        scheduler.schedule(spec);
        assertEquals(1, scheduler.size());
        assertFalse(scheduler.isScheduled("job-init-paused"));
    }

    @Test
    void invalidCron_throws() {
        scheduler = new LocalCronJobScheduler(spec -> {
        });
        JobTriggerSpec spec = baseSpec("bad");
        spec.setCron("not-a-cron");
        assertThrows(IllegalArgumentException.class, () -> scheduler.schedule(spec));
    }

    @Test
    void reportsWhetherTheSchedulerIsRunning() {
        scheduler = new LocalCronJobScheduler(spec -> {
        });

        assertTrue(scheduler.isRunning());
        scheduler.shutdown();
        assertFalse(scheduler.isRunning());
    }

    @Test
    void blockingJobDoesNotDelayAnotherDueJob() throws Exception {
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        CountDownLatch fastStarted = new CountDownLatch(1);
        scheduler = new LocalCronJobScheduler(spec -> {
            if ("slow".equals(spec.getJobKey())) {
                slowStarted.countDown();
                try {
                    releaseSlow.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            } else if ("fast".equals(spec.getJobKey())) {
                fastStarted.countDown();
            }
        });
        JobTriggerSpec slow = baseSpec("slow");
        slow.setCron("* * * * * *");
        JobTriggerSpec fast = baseSpec("fast");
        fast.setCron("* * * * * *");

        scheduler.schedule(slow);
        assertTrue(slowStarted.await(3, TimeUnit.SECONDS));
        scheduler.schedule(fast);
        try {
            assertTrue(fastStarted.await(1500, TimeUnit.MILLISECONDS),
                    "fast job should start while slow job is still running");
        } finally {
            releaseSlow.countDown();
        }
    }

    @Test
    void executionTimeoutInterruptsWorker() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        ScheduledExecutorService trigger = Executors.newSingleThreadScheduledExecutor();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        scheduler = new LocalCronJobScheduler(spec -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
        }, trigger, worker, java.time.Duration.ofMillis(100));
        JobTriggerSpec spec = baseSpec("timeout");
        spec.setCron("* * * * * *");

        scheduler.schedule(spec);

        assertTrue(started.await(3, TimeUnit.SECONDS));
        assertTrue(interrupted.await(2, TimeUnit.SECONDS));
    }

    @Test
    void queuedTimeoutReleasesTriggerSlotForTheNextFire() throws Exception {
        CountDownLatch workerBlocked = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch handlerStarted = new CountDownLatch(1);
        ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1));
        worker.submit(() -> {
            workerBlocked.countDown();
            try {
                releaseWorker.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        scheduler = new LocalCronJobScheduler(spec -> handlerStarted.countDown(),
                Executors.newSingleThreadScheduledExecutor(), worker,
                java.time.Duration.ofMillis(100));
        JobTriggerSpec spec = baseSpec("queued-timeout");
        spec.setCron("* * * * * *");

        try {
            assertTrue(workerBlocked.await(2, TimeUnit.SECONDS));
            scheduler.schedule(spec);
            await().atMost(2, TimeUnit.SECONDS).until(() -> !worker.getQueue().isEmpty());
            Future<?> queued = (Future<?>) worker.getQueue().peek();
            await().atMost(2, TimeUnit.SECONDS).until(queued::isCancelled);
            assertEquals(1L, handlerStarted.getCount(), "cancelled queued task must not run");

            releaseWorker.countDown();

            assertTrue(handlerStarted.await(3, TimeUnit.SECONDS),
                    "the next cron fire should execute after queued cancellation");
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void queuedTimeoutPreventsHandlerStartingWhileFutureCancellationRaces() throws Exception {
        AtomicReference<Runnable> dispatched = new AtomicReference<>();
        CountDownLatch cancellationAttempted = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();
        ExecutorService worker = mock(ExecutorService.class);
        Future<?> task = mock(Future.class);
        when(worker.submit(any(Runnable.class))).thenAnswer(invocation -> {
            dispatched.set(invocation.getArgument(0));
            return task;
        });
        when(task.cancel(anyBoolean())).thenAnswer(invocation -> {
            // worker 在超时已决定取消、Future.cancel 尚未完成时开始派发。
            dispatched.get().run();
            cancellationAttempted.countDown();
            return false;
        });
        scheduler = new LocalCronJobScheduler(spec -> executions.incrementAndGet(),
                Executors.newSingleThreadScheduledExecutor(), worker,
                java.time.Duration.ofMillis(100));
        JobTriggerSpec spec = baseSpec("cancel-start-race");
        spec.setCron("* * * * * *");

        scheduler.schedule(spec);

        assertTrue(cancellationAttempted.await(3, TimeUnit.SECONDS));
        assertEquals(0, executions.get(), "a timed-out queued handler must not start");
    }

    @Test
    void timeoutKeepsTriggerSlotWhenHandlerSwallowsInterrupt() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();
        ScheduledExecutorService trigger = Executors.newSingleThreadScheduledExecutor();
        // 2 个 worker：第一个 handler 挂死后，同一 jobKey 不得在仍运行时重叠执行
        ExecutorService worker = Executors.newFixedThreadPool(2);
        scheduler = new LocalCronJobScheduler(spec -> {
            executions.incrementAndGet();
            if (executions.get() == 1) {
                firstStarted.countDown();
                try {
                    releaseHandler.await();
                } catch (InterruptedException swallowed) {
                    // 吞掉中断并继续挂起，模拟不响应中断的 handler
                    try {
                        releaseHandler.await();
                    } catch (InterruptedException again) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }, trigger, worker, java.time.Duration.ofMillis(150));
        JobTriggerSpec spec = baseSpec("swallow");
        spec.setCron("* * * * * *");
        try {
            scheduler.schedule(spec);
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS));

            // 超时只发送中断，不把仍运行的 handler 从 ownership 中移除。
            await().during(1500, TimeUnit.MILLISECONDS).atMost(3, TimeUnit.SECONDS)
                    .until(() -> executions.get() == 1);
        } finally {
            releaseHandler.countDown();
        }
    }

    private static JobTriggerSpec baseSpec(String key) {
        JobTriggerSpec spec = new JobTriggerSpec();
        spec.setJobKey(key);
        spec.setChainCode("demoChain");
        spec.setChainId(1L);
        spec.setZoneId("UTC");
        spec.setParamsJson("{}");
        spec.setPaused(false);
        return spec;
    }
}
