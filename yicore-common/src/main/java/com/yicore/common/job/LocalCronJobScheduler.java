/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * 本地 cron 调度：基于 {@link ScheduledExecutorService} + Spring {@link CronExpression}。
 * <p>
 * 不依赖外部调度中心；单机进程内有效。进程退出时通过 {@link #shutdown()} 释放线程。
 */
public class LocalCronJobScheduler implements JobScheduler, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(LocalCronJobScheduler.class);
    private static final int DEFAULT_WORKER_THREADS = 4;
    private static final int DEFAULT_QUEUE_CAPACITY = 100;
    private static final Duration DEFAULT_EXECUTION_TIMEOUT = Duration.ofMinutes(5);

    private final JobHandler jobHandler;
    private final ScheduledExecutorService triggerExecutor;
    private final ExecutorService workerExecutor;
    private final long executionTimeoutMs;
    private final ConcurrentHashMap<String, ScheduledFuture<?>> futures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JobTriggerSpec> specs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ExecutionHandle> runningTasks = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    // 触发点是"一次性"的：worker 队列满被拒绝时该次 cron 触发永久丢失（不重试不补偿），
    // 计数器 + 结构化日志让丢失可被监控发现，而不是只有一条散落的 error 日志。
    private final LongAdder droppedTriggers = new LongAdder();

    public LocalCronJobScheduler(JobHandler jobHandler) {
        this(jobHandler, DEFAULT_WORKER_THREADS, DEFAULT_QUEUE_CAPACITY,
                DEFAULT_EXECUTION_TIMEOUT);
    }

    public LocalCronJobScheduler(
            JobHandler jobHandler,
            int workerThreads,
            int queueCapacity,
            Duration executionTimeout) {
        this(jobHandler, newTriggerExecutor(),
                newWorkerExecutor(workerThreads, queueCapacity), executionTimeout);
    }

    public LocalCronJobScheduler(JobHandler jobHandler, ScheduledExecutorService executor) {
        this(jobHandler, executor,
                newWorkerExecutor(DEFAULT_WORKER_THREADS, DEFAULT_QUEUE_CAPACITY),
                DEFAULT_EXECUTION_TIMEOUT);
    }

    public LocalCronJobScheduler(
            JobHandler jobHandler,
            ScheduledExecutorService triggerExecutor,
            ExecutorService workerExecutor,
            Duration executionTimeout) {
        this.jobHandler = Objects.requireNonNull(jobHandler, "jobHandler");
        this.triggerExecutor = Objects.requireNonNull(triggerExecutor, "triggerExecutor");
        this.workerExecutor = Objects.requireNonNull(workerExecutor, "workerExecutor");
        if (executionTimeout == null || executionTimeout.isZero() || executionTimeout.isNegative()) {
            throw new IllegalArgumentException("executionTimeout must be positive");
        }
        this.executionTimeoutMs = executionTimeout.toMillis();
    }

    @Override
    public JobProvider provider() {
        return JobProvider.LOCAL;
    }

    @Override
    public synchronized JobSyncResult schedule(JobTriggerSpec spec) {
        ensureOpen();
        validate(spec);
        if (spec.isPaused()) {
            log.info("LocalCron skip schedule (paused): {}", spec.getJobKey());
            specs.put(spec.getJobKey(), copyOf(spec));
            cancelFuture(spec.getJobKey());
            return JobSyncResult.synced(null);
        }
        doSchedule(copyOf(spec));
        return JobSyncResult.synced(null);
    }

    @Override
    public synchronized JobSyncResult update(JobTriggerSpec spec) {
        return schedule(spec);
    }

    @Override
    public synchronized void pause(String jobKey) {
        ensureOpen();
        requireKey(jobKey);
        JobTriggerSpec existing = specs.get(jobKey);
        if (existing != null) {
            existing.setPaused(true);
        }
        cancelFuture(jobKey);
        log.info("LocalCron paused: {}", jobKey);
    }

    @Override
    public synchronized void resume(String jobKey) {
        ensureOpen();
        requireKey(jobKey);
        JobTriggerSpec existing = specs.get(jobKey);
        if (existing == null) {
            throw new IllegalArgumentException("unknown jobKey: " + jobKey);
        }
        existing.setPaused(false);
        doSchedule(copyOf(existing));
        log.info("LocalCron resumed: {}", jobKey);
    }

    @Override
    public synchronized void remove(JobTriggerSpec spec) {
        ensureOpen();
        String jobKey = spec.getJobKey();
        requireKey(jobKey);
        cancelFuture(jobKey);
        specs.remove(jobKey);
        log.info("LocalCron removed: {}", jobKey);
    }

    public int size() {
        return specs.size();
    }

    public boolean isScheduled(String jobKey) {
        ScheduledFuture<?> f = futures.get(jobKey);
        return f != null && !f.isCancelled() && !f.isDone();
    }

    /** Whether this scheduler still accepts and executes work. */
    public boolean isRunning() {
        return !closed.get();
    }

    public void shutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        futures.values().forEach(f -> f.cancel(false));
        futures.clear();
        specs.clear();
        runningTasks.values().forEach(handle -> {
            Future<?> task = handle.task;
            if (task != null) {
                task.cancel(true);
            }
        });
        runningTasks.clear();
        triggerExecutor.shutdownNow();
        workerExecutor.shutdownNow();
    }

    @Override
    public void close() {
        shutdown();
    }

    private void doSchedule(JobTriggerSpec spec) {
        specs.put(spec.getJobKey(), spec);
        cancelFuture(spec.getJobKey());
        long delayMs = nextDelayMs(spec);
        if (delayMs < 0) {
            log.warn("LocalCron no next fire for {}: cron={}", spec.getJobKey(), spec.getCron());
            return;
        }
        ScheduledFuture<?> future = triggerExecutor.schedule(
                () -> fireAndReschedule(spec.getJobKey()),
                delayMs,
                TimeUnit.MILLISECONDS);
        futures.put(spec.getJobKey(), future);
        log.debug("LocalCron scheduled {} in {}ms", spec.getJobKey(), delayMs);
    }

    private void fireAndReschedule(String jobKey) {
        JobTriggerSpec spec = specs.get(jobKey);
        if (spec == null || spec.isPaused()) {
            return;
        }
        JobTriggerSpec executionSpec = copyOf(spec);
        // 先按墙上时钟安排下一次，再把业务执行交给有界 worker 池。
        synchronized (this) {
            JobTriggerSpec current = specs.get(jobKey);
            if (current != null && !current.isPaused() && !closed.get()) {
                doSchedule(copyOf(current));
            }
        }
        submitExecution(jobKey, executionSpec);
    }

    private void submitExecution(String jobKey, JobTriggerSpec spec) {
        ExecutionHandle handle = new ExecutionHandle();
        if (runningTasks.putIfAbsent(jobKey, handle) != null) {
            log.warn("LocalCron skipped overlapping fire jobKey={}", jobKey);
            return;
        }
        Future<?> task;
        try {
            task = workerExecutor.submit(() -> {
                if (!handle.state.compareAndSet(ExecutionState.QUEUED, ExecutionState.RUNNING)) {
                    return;
                }
                try {
                    jobHandler.execute(spec);
                } catch (Exception failure) {
                    log.error("LocalCron handler failed jobKey={}: {}",
                            jobKey, failure.getMessage(), failure);
                } finally {
                    handle.state.set(ExecutionState.FINISHED);
                    runningTasks.remove(jobKey, handle);
                }
            });
        } catch (RejectedExecutionException rejected) {
            runningTasks.remove(jobKey, handle);
            droppedTriggers.increment();
            log.error("LocalCron TRIGGER DROPPED (worker queue full, no retry/compensation): "
                            + "jobKey={}, cumulativeDropped={}",
                    jobKey, droppedTriggers.sum(), rejected);
            return;
        }
        handle.task = task;
        try {
            triggerExecutor.schedule(
                    () -> interruptTimedOutTask(jobKey, handle),
                    executionTimeoutMs,
                    TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException rejected) {
            if (!closed.get()) {
                log.error("LocalCron could not schedule timeout jobKey={}", jobKey, rejected);
            }
        }
    }

    /** 累计丢失的 cron 触发次数（队列满被拒绝）；供监控/健康检查读取。 */
    public long droppedTriggerCount() {
        return droppedTriggers.sum();
    }

    private void interruptTimedOutTask(String jobKey, ExecutionHandle handle) {
        Future<?> task = handle.task;
        if (runningTasks.get(jobKey) == handle && task != null && !task.isDone()) {
            // 与 worker 竞争启动权；Future 的取消状态不能证明 handler 已经退出。
            if (handle.state.compareAndSet(ExecutionState.QUEUED, ExecutionState.FINISHED)) {
                task.cancel(false);
                runningTasks.remove(jobKey, handle);
                log.error("LocalCron queued execution timed out after {}ms jobKey={}; "
                                + "cancelled before the handler started, releasing the trigger slot",
                        executionTimeoutMs, jobKey);
            } else if (handle.state.get() == ExecutionState.RUNNING) {
                log.error("LocalCron execution timed out after {}ms jobKey={}; "
                                + "handler did not finish in time, interrupting while retaining "
                                + "the trigger slot until the handler exits",
                        executionTimeoutMs, jobKey);
                task.cancel(true);
            }
        }
    }

    private enum ExecutionState { QUEUED, RUNNING, FINISHED }

    private static final class ExecutionHandle {
        private final AtomicReference<ExecutionState> state = new AtomicReference<>(ExecutionState.QUEUED);
        private volatile Future<?> task;
    }

    private long nextDelayMs(JobTriggerSpec spec) {
        CronExpression cron = CronExpression.parse(spec.getCron());
        ZoneId zone = resolveZone(spec.getZoneId());
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime next = cron.next(now);
        if (next == null) {
            return -1;
        }
        long ms = Duration.between(now, next).toMillis();
        return Math.max(ms, 0);
    }

    private static ZoneId resolveZone(String zoneId) {
        if (zoneId == null || zoneId.isBlank()) {
            return ZoneId.of("Asia/Shanghai");
        }
        try {
            return ZoneId.of(zoneId.trim());
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("invalid zoneId: " + zoneId, e);
        }
    }

    private void cancelFuture(String jobKey) {
        ScheduledFuture<?> f = futures.remove(jobKey);
        if (f != null) {
            f.cancel(false);
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("LocalCronJobScheduler already shut down");
        }
    }

    private static void requireKey(String jobKey) {
        if (jobKey == null || jobKey.isBlank()) {
            throw new IllegalArgumentException("jobKey is required");
        }
    }

    /** Validate the exact LOCAL scheduling contract before persisting desired state. */
    public static void validate(JobTriggerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("spec is required");
        }
        requireKey(spec.getJobKey());
        if (spec.getCron() == null || spec.getCron().isBlank()) {
            throw new IllegalArgumentException("cron is required");
        }
        // 预校验 cron
        CronExpression.parse(spec.getCron());
        resolveZone(spec.getZoneId());
    }

    private static JobTriggerSpec copyOf(JobTriggerSpec src) {
        JobTriggerSpec c = new JobTriggerSpec();
        c.setTriggerId(src.getTriggerId());
        c.setJobKey(src.getJobKey());
        c.setChainCode(src.getChainCode());
        c.setChainId(src.getChainId());
        c.setCron(src.getCron());
        c.setZoneId(src.getZoneId());
        c.setParamsJson(src.getParamsJson());
        c.setPaused(src.isPaused());
        c.setXxlJobId(src.getXxlJobId());
        return c;
    }

    private static ScheduledExecutorService newTriggerExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable ->
                daemonThread(runnable, "yicore-local-cron"));
    }

    private static ExecutorService newWorkerExecutor(int workerThreads, int queueCapacity) {
        if (workerThreads <= 0) {
            throw new IllegalArgumentException("workerThreads must be positive");
        }
        if (queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be positive");
        }
        AtomicInteger sequence = new AtomicInteger();
        return new ThreadPoolExecutor(
                workerThreads,
                workerThreads,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                runnable -> daemonThread(
                        runnable, "yicore-local-job-" + sequence.incrementAndGet()),
                new ThreadPoolExecutor.AbortPolicy());
    }

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }
}
