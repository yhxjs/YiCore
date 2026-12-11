/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.yicore.engine.cluster.RegistryInstanceId;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackAttemptResult;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.util.PayloadSanitizeUtil;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public final class CallbackDeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(CallbackDeliveryWorker.class);
    private static final int ERROR_MAX_BYTES = 1000;

    private final CallbackDeliveryLeaseService leases;
    private final CallbackDeliveryPayloadCodec codec;
    private final EncryptedWebhookCallbackSender sender;
    private final CallbackDeliveryLogMirror logMirror;
    private final ExecutionProperties properties;
    private final String owner;
    private final Executor executor;
    private final Clock clock;
    private final Semaphore capacity;
    private final Map<Long, String> activeDeliveries = new ConcurrentHashMap<>();
    /** 心跳独占单线程执行器：续约周期受 DB 抖动影响时不拖垮共享调度池上的轮询/恢复任务。 */
    private final ScheduledExecutorService heartbeatExecutor;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private OperationalMetrics operationalMetrics;

    @Autowired
    public CallbackDeliveryWorker(
            CallbackDeliveryLeaseService leases,
            CallbackDeliveryPayloadCodec codec,
            EncryptedWebhookCallbackSender sender,
            CallbackDeliveryLogMirror logMirror,
            ExecutionProperties properties,
            RegistryInstanceId instanceId,
            @Qualifier("ycCallbackExecutor") Executor executor) {
        this(leases, codec, sender, logMirror, properties, instanceId,
                executor, Clock.systemUTC());
    }

    CallbackDeliveryWorker(
            CallbackDeliveryLeaseService leases,
            CallbackDeliveryPayloadCodec codec,
            EncryptedWebhookCallbackSender sender,
            CallbackDeliveryLogMirror logMirror,
            ExecutionProperties properties,
            RegistryInstanceId instanceId,
            Executor executor,
            Clock clock) {
        this.leases = Objects.requireNonNull(leases, "leases");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.logMirror = Objects.requireNonNull(logMirror, "logMirror");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.owner = Objects.requireNonNull(instanceId, "instanceId").get();
        this.executor = Objects.requireNonNull(executor, "executor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(
                    runnable, properties.getCallback().getThreadNamePrefix() + "heartbeat-1");
            thread.setDaemon(true);
            return thread;
        });
        this.capacity = new Semaphore(
                Math.max(1, properties.getCallback().getMaxInFlight()));
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    @Scheduled(fixedDelayString = "${yicore.execution.callback.poll-delay-ms:1000}")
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
            YcCallbackDelivery delivery;
            try {
                delivery = leases.claimNext(
                        owner,
                        now,
                        now.plusMillis(leaseDurationMs()));
            } catch (RuntimeException failure) {
                capacity.release();
                recordJob(null, "claim_failed", 1);
                log.warn("callback delivery claim failed owner={}: {}",
                        owner, safeError(failure.getMessage()));
                break;
            }
            if (delivery == null) {
                capacity.release();
                break;
            }
            recordJob(delivery, "claimed", 1);
            activeDeliveries.put(delivery.getDeliveryId(), delivery.getLeaseOwner());
            try {
                executor.execute(() -> {
                    try {
                        process(delivery);
                    } finally {
                        activeDeliveries.remove(delivery.getDeliveryId(), delivery.getLeaseOwner());
                        capacity.release();
                    }
                });
                submitted++;
            } catch (RejectedExecutionException failure) {
                activeDeliveries.remove(delivery.getDeliveryId(), delivery.getLeaseOwner());
                capacity.release();
                if (operationalMetrics != null) {
                    operationalMetrics.recordExecutionRejected();
                }
                recordJob(null, "rejected", 1);
                if (leases.requeueRejectedClaim(
                        delivery.getDeliveryId(),
                        delivery.getLeaseOwner(),
                        now,
                        "LOCAL_EXECUTOR_REJECTED",
                        "local callback capacity rejected claim",
                        now)) {
                    logMirror.update(
                            delivery.getExecId(),
                            Math.max(0, attempts(delivery) - 1),
                            "PENDING");
                    recordJob(delivery, "retried", 1);
                }
                break;
            } catch (RuntimeException failure) {
                activeDeliveries.remove(delivery.getDeliveryId(), delivery.getLeaseOwner());
                capacity.release();
                log.error("callback delivery submit failed deliveryId={} execId={} deliveryKey={}: {}",
                        delivery.getDeliveryId(), delivery.getExecId(),
                        delivery.getDeliveryKey(),
                        safeError(failure.getMessage()), failure);
                continue;
            }
        }
        return submitted;
    }

    void process(YcCallbackDelivery delivery) {
        long startedNanos = System.nanoTime();
        CallbackDeliveryEnvelope envelope;
        try {
            envelope = codec.decrypt(delivery.getPayloadCiphertext());
        } catch (RuntimeException failure) {
            finishDeadLetter(
                    delivery,
                    null,
                    "PAYLOAD_DECRYPTION_FAILED",
                    safeError(failure.getMessage()),
                    startedNanos);
            return;
        }

        CallbackAttemptResult attempt;
        try {
            attempt = sender.sendOnce(
                    envelope.context(),
                    envelope.callbackPath(),
                    envelope.payload(),
                    delivery.getExecId(),
                    delivery.getDeliveryKey());
        } catch (RuntimeException failure) {
            finishDeadLetter(
                    delivery,
                    null,
                    "CALLBACK_PREPARATION_FAILED",
                    safeError(failure.getMessage()),
                    startedNanos);
            return;
        }

        switch (attempt.outcome()) {
            case DELIVERED -> finishDelivered(
                    delivery, attempt.httpStatus(), startedNanos);
            case RETRYABLE -> retryOrDeadLetter(delivery, attempt, startedNanos);
            case PERMANENT -> finishDeadLetter(
                    delivery,
                    attempt.httpStatus(),
                    attempt.errorCode(),
                    safeError(attempt.errorMessage()),
                    startedNanos);
        }
    }

    @PostConstruct
    void startHeartbeat() {
        long delayMs = Math.max(1L, properties.getCallback().getHeartbeatDelayMs());
        heartbeatExecutor.scheduleWithFixedDelay(
                this::renewLeasesSafely, delayMs, delayMs, TimeUnit.MILLISECONDS);
    }

    public int renewLeases() {
        Instant now = clock.instant();
        Instant leaseUntil = now.plusMillis(leaseDurationMs());
        int renewed = 0;
        for (Map.Entry<Long, String> active : activeDeliveries.entrySet()) {
            if (leases.renewOwnedLease(active.getKey(), active.getValue(), leaseUntil, now)) {
                renewed++;
            }
        }
        return renewed;
    }

    @Scheduled(fixedDelayString = "${yicore.execution.callback.recovery-delay-ms:10000}")
    public int recoverExpiredLeases() {
        int recovered = leases.recoverExpired(clock.instant());
        recordJob(null, "recovered", recovered);
        return recovered;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        recoverExpiredLeases();
    }

    @PreDestroy
    void stopClaiming() {
        accepting.set(false);
        stopHeartbeat();
    }

    private void renewLeasesSafely() {
        try {
            renewLeases();
        } catch (RuntimeException failure) {
            log.warn("callback delivery heartbeat failed owner={}: {}",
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
        return Math.max(1L, properties.getCallback().getShutdownGraceMs());
    }

    private void finishDelivered(
            YcCallbackDelivery delivery,
            Integer httpStatus,
            long startedNanos) {
        if (leases.finishDelivered(
                delivery.getDeliveryId(), delivery.getLeaseOwner(), httpStatus, clock.instant())) {
            logMirror.update(delivery.getExecId(), attempts(delivery), "SUCCESS");
            recordJob(delivery, "delivered", 1);
            recordTerminal("success", startedNanos);
        }
    }

    private void retryOrDeadLetter(
            YcCallbackDelivery delivery,
            CallbackAttemptResult attempt,
            long startedNanos) {
        if (attempts(delivery) >= maxAttempts(delivery)) {
            finishDeadLetter(
                    delivery,
                    attempt.httpStatus(),
                    attempt.errorCode(),
                    safeError(attempt.errorMessage()),
                    startedNanos);
            return;
        }
        Instant now = clock.instant();
        if (leases.requeueOwned(
                delivery.getDeliveryId(),
                delivery.getLeaseOwner(),
                now.plusMillis(backoffMs(attempts(delivery))),
                attempt.httpStatus(),
                attempt.errorCode(),
                safeError(attempt.errorMessage()),
                now)) {
            logMirror.update(delivery.getExecId(), attempts(delivery), "PENDING");
            recordJob(delivery, "retried", 1);
        }
    }

    private void finishDeadLetter(
            YcCallbackDelivery delivery,
            Integer httpStatus,
            String errorCode,
            String errorMessage,
            long startedNanos) {
        if (leases.finishDeadLetter(
                delivery.getDeliveryId(),
                delivery.getLeaseOwner(),
                httpStatus,
                errorCode,
                safeError(errorMessage),
                clock.instant())) {
            logMirror.update(delivery.getExecId(), attempts(delivery), "FAILED");
            recordJob(delivery, "dead_lettered", 1);
            recordTerminal("failed", startedNanos);
        }
    }

    private long backoffMs(int attemptCount) {
        List<Duration> backoff = properties.getCallback().backoffMsList();
        int index = Math.max(0, Math.min(attemptCount - 1, backoff.size() - 1));
        return backoff.get(index).toMillis();
    }

    private long leaseDurationMs() {
        return Math.max(1L, properties.getCallback().getLeaseDurationMs());
    }

    private static int attempts(YcCallbackDelivery delivery) {
        return delivery.getAttemptCount() != null
                ? Math.max(0, delivery.getAttemptCount()) : 0;
    }

    private static int maxAttempts(YcCallbackDelivery delivery) {
        return delivery.getMaxAttempts() != null
                ? Math.max(1, delivery.getMaxAttempts()) : 1;
    }

    private static String safeError(String message) {
        return PayloadSanitizeUtil.sanitizeAndTruncate(
                StringUtils.defaultIfBlank(message, "unknown callback failure"),
                ERROR_MAX_BYTES);
    }

    private void recordTerminal(String outcome, long startedNanos) {
        if (operationalMetrics != null) {
            operationalMetrics.recordCallbackDelivery(
                    outcome, System.nanoTime() - startedNanos);
        }
    }

    private void recordJob(
            YcCallbackDelivery delivery,
            String outcome,
            long count) {
        if (operationalMetrics == null) {
            return;
        }
        String source = delivery != null && delivery.getSource() != null
                ? delivery.getSource().toLowerCase(Locale.ROOT)
                : "unknown";
        operationalMetrics.recordCallbackDeliveryJob(source, outcome, count);
    }
}
