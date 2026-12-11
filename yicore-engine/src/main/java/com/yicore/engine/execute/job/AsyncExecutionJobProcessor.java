/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.service.YcExecuteService;
import com.yicore.engine.util.PayloadSanitizeUtil;
import com.yicore.runtime.budget.CancellationSource;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

/** Executes and checkpoints one owned job; polling and process lifecycle belong to the Worker. */
final class AsyncExecutionJobProcessor {
    private static final Logger log = LoggerFactory.getLogger(AsyncExecutionJobProcessor.class);
    private static final int ERROR_MAX_BYTES = 1000;
    private static final String EXECUTE_MODE = "webhook";
    private static final String PERMANENT_EXECUTION_STATUS = "PERMANENT_FAILURE";
    private final AsyncExecutionLeaseService leases;
    private final AsyncExecutionRecoveryService recovery;
    private final AsyncExecutionPayloadCodec codec;
    private final YcExecuteService executeService;
    private final EncryptedWebhookCallbackDispatcher callbackDeliveries;
    private final ExecutionProperties properties;
    private final Clock clock;
    private final BiConsumer<Long, String> onLeaseLost;
    private OperationalMetrics operationalMetrics;

    AsyncExecutionJobProcessor(AsyncExecutionLeaseService leases,
            AsyncExecutionRecoveryService recovery, AsyncExecutionPayloadCodec codec,
            YcExecuteService executeService, EncryptedWebhookCallbackDispatcher callbackDeliveries,
            ExecutionProperties properties, Clock clock, BiConsumer<Long, String> onLeaseLost) {
        this.leases = Objects.requireNonNull(leases, "leases");
        this.recovery = Objects.requireNonNull(recovery, "recovery");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.executeService = Objects.requireNonNull(executeService, "executeService");
        this.callbackDeliveries = Objects.requireNonNull(callbackDeliveries, "callbackDeliveries");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.onLeaseLost = Objects.requireNonNull(onLeaseLost, "onLeaseLost");
    }

    void setOperationalMetrics(OperationalMetrics metrics) {
        operationalMetrics = metrics;
    }

    void process(YcExecutionJob job, CancellationSource cancellation) {
        if (cancellation.token().isCancelled()) {
            return;
        }
        AsyncExecutionEnvelope envelope;
        try {
            envelope = codec.decryptEnvelope(job.getPayloadCiphertext());
        } catch (RuntimeException failure) {
            finishPermanent(job, ExecutionJobFailureStage.WORKER,
                    "PAYLOAD_DECRYPTION_FAILED", failure.getMessage());
            return;
        }

        YcDebugResultVO result;
        if (StringUtils.isBlank(job.getResultCiphertext())) {
            try {
                AsyncExecutionRecoveryService.Recovery recovered =
                        recovery.recover(job.getExecId(), job.getTraceId());
                if (recovered.state()
                        == AsyncExecutionRecoveryService.RecoveryState.INDETERMINATE) {
                    finishIndeterminate(job, recovered.message());
                    return;
                }
                result = execute(job, envelope, cancellation);
            } catch (RuntimeException failure) {
                if (cancellation.token().isCancelled()) return;
                if (StringUtils.isNotBlank(job.getResultCiphertext())) {
                    try {
                        result = codec.decryptResult(job.getResultCiphertext());
                    } catch (RuntimeException invalidCheckpoint) {
                        finishPermanent(job, ExecutionJobFailureStage.WORKER,
                                "RESULT_DECRYPTION_FAILED", invalidCheckpoint.getMessage());
                        return;
                    }
                } else if (retryableExecutionFailure(failure)) {
                    retryOrDeadLetter(
                            job,
                            ExecutionJobFailureStage.EXECUTION,
                            errorCode(failure),
                            "EXECUTION_RETRY_EXHAUSTED",
                            failure.getMessage());
                    return;
                } else {
                    result = permanentFailureResult(job, failure);
                }
            }

            if (cancellation.token().isCancelled()) return;
            YcDebugResultVO previousCheckpoint = StringUtils.isBlank(job.getResultCiphertext())
                    ? null : codec.decryptResult(job.getResultCiphertext());
            if (previousCheckpoint == null
                    || !Objects.equals(previousCheckpoint.getTraceStatus(), result.getTraceStatus())) {
                try {
                    String checkpoint = codec.encryptResult(result);
                    if (!leases.checkpointResult(job.getExecId(), job.getLeaseOwner(), checkpoint, clock.instant())) {
                        onLeaseLost.accept(job.getExecId(), job.getLeaseOwner());
                        return;
                    }
                    job.setResultCiphertext(checkpoint);
                } catch (RuntimeException failure) {
                    if (previousCheckpoint == null) {
                        retryOrDeadLetter(job, ExecutionJobFailureStage.WORKER, "RESULT_CHECKPOINT_FAILED",
                                "RESULT_CHECKPOINT_RETRY_EXHAUSTED", failure.getMessage());
                        return;
                    }
                    // 已有完整业务结果；可选的轨迹状态升级失败不阻塞真实结果投递。
                    log.warn("async execution trace-status checkpoint refresh failed execId={} failure={}",
                            job.getExecId(), failure.getClass().getSimpleName());
                    result = previousCheckpoint;
                }
            }
        } else {
            try {
                result = codec.decryptResult(job.getResultCiphertext());
            } catch (RuntimeException failure) {
                finishPermanent(job, ExecutionJobFailureStage.WORKER,
                        "RESULT_DECRYPTION_FAILED", failure.getMessage());
                return;
            }
        }

        if (cancellation.token().isCancelled()) return;
        try {
            callbackDeliveries.dispatch(
                    CallbackDeliverySource.ASYNC,
                    context(envelope),
                    envelope.callbackPath(),
                    toPayload(result, job.getExecId(), envelope),
                    job.getExecId());
        } catch (RuntimeException failure) {
            retryOrDeadLetter(
                    job,
                    ExecutionJobFailureStage.CALLBACK,
                    "CALLBACK_OUTBOX_FAILED",
                    "CALLBACK_OUTBOX_RETRY_EXHAUSTED",
                    failure.getMessage());
            return;
        }
        finishExecution(job, result);
    }

    private YcDebugResultVO execute(
            YcExecutionJob job,
            AsyncExecutionEnvelope envelope,
            CancellationSource cancellation) {
        YcDebugRequest request = new YcDebugRequest();
        request.setChainName(envelope.chainName());
        request.setParams(envelope.params());
        YcExecuteOptions options = YcExecuteOptions.builder()
                .executeMode(EXECUTE_MODE)
                .consumerCode(envelope.consumerCode())
                .executionTenantId(envelope.tenantId())
                .pinnedVersion(envelope.pinnedVersion())
                .pinnedHash(envelope.pinnedHash())
                .environmentCode(envelope.environmentCode())
                .preassignedExecId(job.getExecId())
                .preassignedTraceId(job.getTraceId())
                .asyncFlag(true)
                .callbackRequested(true)
                .idempotencyKey(envelope.storageIdempotencyKey())
                .returnFailureVo(true)
                .cancellationSource(cancellation)
                .resultCheckpoint(result -> {
                    cancellation.token().throwIfCancelled("async-result-checkpoint");
                    YcDebugResultVO checkpointResult = result.toResponse();
                    // 终态日志尚未提交；崩溃恢复不能提前宣称轨迹完整。
                    checkpointResult.setTraceStatus("INCOMPLETE");
                    String checkpoint = codec.encryptResult(checkpointResult);
                    boolean saved;
                    try {
                        saved = leases.checkpointResult(job.getExecId(), job.getLeaseOwner(),
                                checkpoint, clock.instant());
                    } catch (RuntimeException failure) {
                        throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                                "Unable to persist complete execution result checkpoint", failure);
                    }
                    if (!saved) {
                        onLeaseLost.accept(job.getExecId(), job.getLeaseOwner());
                        throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                                "Execution result checkpoint lease was lost");
                    }
                    job.setResultCiphertext(checkpoint);
                })
                .build();
        return executeService.execute(request, options);
    }

    private void finishExecution(YcExecutionJob job, YcDebugResultVO result) {
        Instant now = clock.instant();
        if (Boolean.TRUE.equals(result.getSuccess())) {
            if (leases.finishOwned(
                    job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.SUCCEEDED,
                    null, null, null, null, now)) {
                recordJobs("succeeded", 1);
            }
            return;
        }
        boolean permanent = PERMANENT_EXECUTION_STATUS.equals(result.getExecutionStatus());
        if (leases.finishOwned(
                job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.FAILED,
                ExecutionJobFailureStage.EXECUTION,
                permanent ? "EXECUTION_PERMANENT" : "BUSINESS_FAILURE",
                safeError(result.getMessage()),
                permanent ? now : null,
                now)) {
            recordJobs("failed", 1);
            if (permanent) {
                recordJobs("dead_lettered", 1);
            }
        }
    }

    private void retryOrDeadLetter(
            YcExecutionJob job,
            ExecutionJobFailureStage stage,
            String retryCode,
            String exhaustedCode,
            String message) {
        Instant now = clock.instant();
        String safeMessage = safeError(message);
        if (job.getAttemptCount() >= Math.max(1, job.getMaxAttempts())) {
            if (leases.finishOwned(
                    job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.FAILED,
                    stage, exhaustedCode, safeMessage, now, now)) {
                recordJobs("failed", 1);
                recordJobs("dead_lettered", 1);
            }
            return;
        }
        if (leases.requeueOwned(
                job.getExecId(),
                job.getLeaseOwner(),
                now.plusMillis(backoffMs(job.getAttemptCount())),
                stage,
                retryCode,
                safeMessage)) {
            recordJobs("retried", 1);
        }
    }

    private void finishPermanent(
            YcExecutionJob job,
            ExecutionJobFailureStage stage,
            String code,
        String message) {
        Instant now = clock.instant();
        if (leases.finishOwned(
                job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.FAILED,
                stage, code, safeError(message), now, now)) {
            recordJobs("failed", 1);
            recordJobs("dead_lettered", 1);
        }
    }

    private void finishIndeterminate(YcExecutionJob job, String message) {
        Instant now = clock.instant();
        if (leases.finishOwned(
                job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.INDETERMINATE,
                ExecutionJobFailureStage.EXECUTION,
                "EXECUTION_OUTCOME_INDETERMINATE",
                safeError(message), null, now)) {
            recordJobs("indeterminate", 1);
        }
    }

    private long backoffMs(int attemptCount) {
        List<Duration> backoff = properties.getAsync().backoffMsList();
        int index = Math.max(0, Math.min(attemptCount - 1, backoff.size() - 1));
        return backoff.get(index).toMillis();
    }

    private static boolean retryableExecutionFailure(RuntimeException failure) {
        if (!(failure instanceof EnginePlatformException platform)) {
            return false;
        }
        return platform.code() == EngineErrorCode.REGISTRY_UNAVAILABLE
                || platform.code() == EngineErrorCode.PERSISTENCE_FAILED;
    }

    private static String errorCode(RuntimeException failure) {
        return failure instanceof EnginePlatformException platform
                ? platform.code().name() : "EXECUTION_TRANSIENT";
    }

    private static YcDebugResultVO permanentFailureResult(
            YcExecutionJob job,
            RuntimeException failure) {
        YcDebugResultVO result = new YcDebugResultVO();
        result.setTraceId(job.getTraceId());
        result.setChainCode(job.getChainName());
        result.setExecutionStatus(PERMANENT_EXECUTION_STATUS);
        result.setSuccess(false);
        result.setMessage(safeError(failure.getMessage()));
        return result;
    }

    private static WebhookRequestContext context(AsyncExecutionEnvelope envelope) {
        return new WebhookRequestContext(
                envelope.consumerCode(),
                envelope.cryptoSuite(),
                envelope.ownKeyFingerprint(),
                envelope.authenticatedAt(), envelope.tenantId(), envelope.environmentCode());
    }

    private static CallbackPayload toPayload(
            YcDebugResultVO result,
            Long execId,
            AsyncExecutionEnvelope envelope) {
        boolean success = result != null && Boolean.TRUE.equals(result.getSuccess());
        CallbackPayload payload = new CallbackPayload();
        payload.setTraceId(result != null ? result.getTraceId() : null);
        payload.setChainVersion(result != null ? result.getChainVersion() : null);
        payload.setCompiledHash(result != null ? result.getCompiledHash() : null);
        payload.setExecId(execId);
        payload.setChainName(envelope.chainName());
        payload.setSuccess(success);
        payload.setStatus(success ? "SUCCESS" : "FAILED");
        payload.setDurationMs(result != null ? result.getDurationMs() : null);
        payload.setMessage(result != null ? result.getMessage() : null);
        payload.setData(result != null ? result.getData() : null);
        if (!success && result != null) {
            payload.setErrorMsg(result.getMessage());
        }
        payload.setIdempotencyKey(envelope.rawIdempotencyKey());
        return payload;
    }

    private static String safeError(String message) {
        return PayloadSanitizeUtil.sanitizeAndTruncate(
                StringUtils.defaultIfBlank(message, "unknown failure"),
                ERROR_MAX_BYTES);
    }

    private void recordJobs(String outcome, long count) {
        if (operationalMetrics != null) {
            operationalMetrics.recordExecutionJobs(outcome, count);
        }
    }

}
