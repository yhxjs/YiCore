/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.cluster.RegistryInstanceId;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.service.YcExecuteService;
import com.yicore.engine.util.PayloadSanitizeUtil;
import com.yicore.runtime.budget.CancellationSource;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public final class AsyncExecutionWorker {

    private static final Logger log = LoggerFactory.getLogger(AsyncExecutionWorker.class);
    private static final String LEASE_LOST_REASON = "lease lost";
    private static final String SHUTDOWN_REASON = "worker shutting down";

    private final AsyncExecutionLeaseService leases;
    private final ExecutionProperties properties;
    private final String owner;
    private final Executor executor;
    private final Clock clock;
    private final Semaphore capacity;
    private final Map<Long, String> activeJobs = new ConcurrentHashMap<>();
    private final ExecutionLeaseManager leaseManager;
    private final AsyncExecutionJobProcessor processor;
    /** 每次领取 -> 可取消句柄；覆盖提交、排队和处理到 finally 清理的完整生命周期。 */
    private final Map<ExecutionClaim, CancellationSource> activeExecutions = new ConcurrentHashMap<>();
    /** 心跳独占单线程执行器：续约周期受 DB 抖动影响时不拖垮共享调度池上的轮询/恢复任务。 */
    private final ScheduledExecutorService heartbeatExecutor;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private OperationalMetrics operationalMetrics;

    @Autowired
    public AsyncExecutionWorker(
            AsyncExecutionLeaseService leases,
            AsyncExecutionRecoveryService recovery,
            AsyncExecutionPayloadCodec codec,
            YcExecuteService executeService,
            EncryptedWebhookCallbackDispatcher callbackDeliveries,
            ExecutionProperties properties,
            RegistryInstanceId instanceId,
            @Qualifier("ycExecuteExecutor") Executor executor) {
        this(leases, recovery, codec, executeService, callbackDeliveries, properties,
                instanceId, executor, Clock.systemUTC());
    }

    AsyncExecutionWorker(
            AsyncExecutionLeaseService leases,
            AsyncExecutionRecoveryService recovery,
            AsyncExecutionPayloadCodec codec,
            YcExecuteService executeService,
            EncryptedWebhookCallbackDispatcher callbackDeliveries,
            ExecutionProperties properties,
            RegistryInstanceId instanceId,
            Executor executor,
            Clock clock) {
        this.leases = Objects.requireNonNull(leases, "leases");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.owner = Objects.requireNonNull(instanceId, "instanceId").get();
        this.executor = Objects.requireNonNull(executor, "executor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.leaseManager = new ExecutionLeaseManager(leases, properties, clock);
        this.processor = new AsyncExecutionJobProcessor(leases, recovery, codec, executeService,
                callbackDeliveries, properties, clock, this::cancelLeaseLostExecution);
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(
                    runnable, properties.getAsync().getThreadNamePrefix() + "heartbeat-1");
            thread.setDaemon(true);
            return thread;
        });
        this.capacity = new Semaphore(Math.addExact(
                properties.getAsync().getMaxPoolSize(),
                properties.getAsync().getQueueCapacity()));
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
        this.leaseManager.setOperationalMetrics(operationalMetrics);
        this.processor.setOperationalMetrics(operationalMetrics);
    }

    @Scheduled(fixedDelayString = "${yicore.execution.async.poll-delay-ms:1000}")
    public int poll() {
        if (!accepting.get()) {
            return 0;
        }
        int claimLimit = capacity.availablePermits();
        if (claimLimit == 0) {
            return 0;
        }
        int submitted = 0;
        Instant now = clock.instant();
        for (int attempt = 0;
                attempt < claimLimit && accepting.get() && capacity.tryAcquire();
                attempt++) {
            YcExecutionJob job;
            try {
                job = leases.claimNext(
                        owner,
                        now,
                        now.plusMillis(leaseManager.leaseDurationMs()));
            } catch (RuntimeException failure) {
                capacity.release();
                recordJobs("claim_failed", 1);
                log.warn("async execution claim failed owner={}: {}",
                        owner, failure.getMessage(), failure);
                break;
            }
            if (job == null) {
                capacity.release();
                break;
            }
            recordJobs("claimed", 1);
            ExecutionClaim claim = new ExecutionClaim(job.getExecId(), job.getLeaseOwner());
            CancellationSource cancellation = new CancellationSource();
            activeExecutions.put(claim, cancellation);
            activeJobs.put(job.getExecId(), job.getLeaseOwner());
            if (!accepting.get()) {
                cancellation.cancel(SHUTDOWN_REASON);
            }
            try {
                executor.execute(() -> {
                    try {
                        process(job, cancellation);
                    } finally {
                        activeJobs.remove(job.getExecId(), job.getLeaseOwner());
                        activeExecutions.remove(claim, cancellation);
                        capacity.release();
                    }
                });
                submitted++;
            } catch (RejectedExecutionException failure) {
                activeJobs.remove(job.getExecId(), job.getLeaseOwner());
                activeExecutions.remove(claim, cancellation);
                capacity.release();
                recordExecutionRejected();
                recordJobs("rejected", 1);
                if (leases.requeueRejectedClaim(
                        job.getExecId(),
                        job.getLeaseOwner(),
                        now,
                        ExecutionJobFailureStage.WORKER,
                        "LOCAL_EXECUTOR_REJECTED",
                        "local worker capacity rejected claimed job")) {
                    recordJobs("retried", 1);
                }
                break;
            } catch (RuntimeException failure) {
                activeJobs.remove(job.getExecId(), job.getLeaseOwner());
                activeExecutions.remove(claim, cancellation);
                capacity.release();
                log.error("async execution submit failed execId={} traceId={}: {}",
                        job.getExecId(), job.getTraceId(),
                        PayloadSanitizeUtil.sanitizeAndTruncate(
                                StringUtils.defaultIfBlank(failure.getMessage(), "unknown failure"), 1000), failure);
                continue;
            }
        }
        return submitted;
    }

    void process(YcExecutionJob job) {
        ExecutionClaim claim = new ExecutionClaim(job.getExecId(), job.getLeaseOwner());
        CancellationSource cancellation = new CancellationSource();
        activeExecutions.put(claim, cancellation);
        try {
            process(job, cancellation);
        } finally {
            activeExecutions.remove(claim, cancellation);
        }
    }

    private void process(YcExecutionJob job, CancellationSource cancellation) {
        if (!accepting.get()) {
            cancellation.cancel(SHUTDOWN_REASON);
        }
        processor.process(job, cancellation);
    }

    @PostConstruct
    void startHeartbeat() {
        long delayMs = Math.max(1L, properties.getAsync().getHeartbeatDelayMs());
        heartbeatExecutor.scheduleWithFixedDelay(
                this::renewLeasesSafely, delayMs, delayMs, TimeUnit.MILLISECONDS);
    }

    public int renewLeases() {
        return leaseManager.renewLeases(activeJobs, this::cancelLeaseLostExecution);
    }

    @Scheduled(fixedDelayString = "${yicore.execution.async.recovery-delay-ms:10000}")
    public int recoverExpiredLeases() {
        return leaseManager.recoverExpiredLeases();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        leaseManager.recoverOnStartup();
    }

    @PreDestroy
    void stopClaiming() {
        accepting.set(false);
        stopHeartbeat();
        activeExecutions.values().forEach(cancellation -> cancellation.cancel(SHUTDOWN_REASON));
    }

    private void renewLeasesSafely() {
        try {
            renewLeases();
        } catch (RuntimeException failure) {
            log.warn("async execution heartbeat failed owner={}: {}",
                    owner, failure.getMessage(), failure);
        }
    }

    private void stopHeartbeat() {
        heartbeatExecutor.shutdown();
        try {
            if (!heartbeatExecutor.awaitTermination(shutdownGraceMs(), TimeUnit.MILLISECONDS)) {
                heartbeatExecutor.shutdownNow();
            }
        } catch (InterruptedException failure) {
            heartbeatExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private long shutdownGraceMs() {
        return Math.max(1L, properties.getAsync().getShutdownGraceMs());
    }

    private void cancelLeaseLostExecution(long execId, String claimOwner) {
        activeJobs.remove(execId, claimOwner);
        CancellationSource cancellation = activeExecutions.get(new ExecutionClaim(execId, claimOwner));
        if (cancellation != null && cancellation.cancel(LEASE_LOST_REASON)) {
            log.warn("async execution cancelled after lease loss execId={} owner={}",
                    execId, claimOwner);
        }
    }

    private record ExecutionClaim(long execId, String owner) {
    }

    boolean activeExecutionTracked(long execId) {
        return activeExecutions.keySet().stream().anyMatch(claim -> claim.execId() == execId);
    }

    private void recordExecutionRejected() {
        if (operationalMetrics != null) {
            operationalMetrics.recordExecutionRejected();
        }
    }

    private void recordJobs(String outcome, long count) {
        if (operationalMetrics != null) {
            operationalMetrics.recordExecutionJobs(outcome, count);
        }
    }
}
