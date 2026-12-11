/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import cn.hutool.core.util.IdUtil;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.vo.YcBizExecuteResultVO;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.ExecutionPhaseTracker;
import com.yicore.engine.execute.IdempotencyRecord;
import com.yicore.engine.execute.WebhookIdempotencyKey;
import com.yicore.engine.execute.YcIdempotencyStore;
import com.yicore.engine.execute.job.AsyncExecutionEnvelope;
import com.yicore.engine.execute.job.AsyncExecutionJobService;
import com.yicore.engine.execute.job.AsyncExecutionJobView;
import com.yicore.engine.execute.job.ExecutionJobStatus;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.config.InteractionTargetValidator;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;
import com.yicore.engine.service.YcBizExecuteService;
import com.yicore.engine.service.YcExecuteService;
import com.yicore.common.web.TraceIdUtil;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class YcBizExecuteServiceImpl implements YcBizExecuteService {

    private static final Logger log = LoggerFactory.getLogger(YcBizExecuteServiceImpl.class);
    private static final String EXECUTE_MODE = "webhook";

    private final YcExecuteService executeService;
    private final YcIdempotencyStore idempotencyStore;
    private final EncryptedWebhookCallbackDispatcher callbackDispatcher;
    private final ExecutionProperties properties;
    private final AsyncExecutionJobService asyncJobService;
    private com.yicore.engine.security.ExecutionAdmission admission;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAdmission(com.yicore.engine.security.ExecutionAdmission admission) { this.admission = admission; }

    public YcBizExecuteServiceImpl(
            YcExecuteService executeService,
            YcIdempotencyStore idempotencyStore,
            EncryptedWebhookCallbackDispatcher callbackDispatcher,
            ExecutionProperties properties,
            AsyncExecutionJobService asyncJobService) {
        this.executeService = executeService;
        this.idempotencyStore = idempotencyStore;
        this.callbackDispatcher = callbackDispatcher;
        this.properties = properties;
        this.asyncJobService = asyncJobService;
    }

    @Override
    public YcBizExecuteResultVO runWebhook(
            YcWebhookExecuteRequest request,
            WebhookRequestContext context) {
        if (request == null || StringUtils.isBlank(request.getChainName()) || context == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "chainName 和交互上下文不能为空");
        }
        String chainName = request.getChainName().trim();
        admission.requireTenant(chainName, context.tenantId());
        admission.requireConsumer(context.consumerCode(), chainName, context.environmentCode());
        boolean async = Boolean.TRUE.equals(request.getAsync());
        String callbackPath = StringUtils.trimToNull(request.getCallbackPath());
        if (async && callbackPath == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "async=true 时 callbackPath 不能为空");
        }
        if (callbackPath != null) {
            callbackPath = InteractionTargetValidator.validatePath(callbackPath);
        }

        String rawIdempotencyKey = WebhookIdempotencyKey.normalizeRaw(
                request.getIdempotencyKey());
        String storageKey = WebhookIdempotencyKey.storageKey(
                context.tenantId(), context.consumerCode(), rawIdempotencyKey);
        boolean idempotencyBypassed = false;
        if (async) {
            AsyncExecutionEnvelope envelope = new AsyncExecutionEnvelope(
                    chainName,
                    request.getParams(),
                    rawIdempotencyKey,
                    storageKey,
                    callbackPath,
                    context.consumerCode(),
                    context.cryptoSuite(),
                    context.ownKeyFingerprint(),
                    context.authenticatedAt(), null, null, context.tenantId(), context.environmentCode());
            return mapAsyncJob(asyncJobService.enqueue(envelope));
        }

        Duration ttl = Duration.ofHours(
                Math.max(1, properties.getIdempotency().getTtlHours()));
        Long preassignedExecId = null;
        String preassignedTraceId = null;
        boolean reservationHeld = false;

        if (storageKey != null) {
            IdempotencyRecord existing;
            try {
                existing = idempotencyStore.get(storageKey);
            } catch (RuntimeException failure) {
                String fallback = handleIdempotencyUnavailable(storageKey, failure);
                if (fallback == null) {
                    idempotencyBypassed = true;
                }
                storageKey = fallback;
                existing = null;
            }
            if (existing != null) {
                return toReplayVo(existing);
            }
        }
        if (storageKey != null) {
            preassignedExecId = IdUtil.getSnowflakeNextId();
            preassignedTraceId = newTraceId();
            IdempotencyRecord pending = pendingRecord(
                    preassignedTraceId, preassignedExecId, chainName);
            boolean began;
            try {
                began = idempotencyStore.tryBegin(storageKey, pending, ttl);
            } catch (RuntimeException failure) {
                String fallback = handleIdempotencyUnavailable(storageKey, failure);
                if (fallback == null) {
                    idempotencyBypassed = true;
                }
                storageKey = fallback;
                began = false;
            }
            if (!began && storageKey != null) {
                IdempotencyRecord existing;
                try {
                    existing = idempotencyStore.get(storageKey);
                } catch (RuntimeException failure) {
                    String fallback = handleIdempotencyUnavailable(storageKey, failure);
                    if (fallback == null) {
                        idempotencyBypassed = true;
                    }
                    storageKey = fallback;
                    existing = null;
                }
                if (existing != null) {
                    return toReplayVo(existing);
                }
                if (storageKey != null) {
                    throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE,
                            "幂等占位已变化，请保持原幂等键稍后重试");
                }
            } else {
                reservationHeld = began;
            }
        }

        if (preassignedExecId == null) {
            preassignedExecId = IdUtil.getSnowflakeNextId();
            preassignedTraceId = newTraceId();
        }

        String activeStorageKey = reservationHeld ? storageKey : null;
        YcDebugRequest debugRequest = new YcDebugRequest();
        debugRequest.setChainName(chainName);
        debugRequest.setParams(request.getParams());

        SyncExecutionResult syncResult = runSync(
                debugRequest,
                context,
                callbackPath,
                rawIdempotencyKey,
                activeStorageKey,
                ttl,
                preassignedTraceId,
                preassignedExecId);
        YcBizExecuteResultVO result = syncResult.result();
        if (idempotencyBypassed || syncResult.idempotencyBypassed()) {
            result.setIdempotencyBypassed(true);
        }
        return result;
    }

    private SyncExecutionResult runSync(
            YcDebugRequest request,
            WebhookRequestContext context,
            String callbackPath,
            String rawIdempotencyKey,
            String storageKey,
            Duration ttl,
            String traceId,
            Long execId) {
        boolean idempotencyBypassed = false;
        ExecutionPhaseTracker phase = new ExecutionPhaseTracker();
        YcExecuteOptions options = buildOptions(
                traceId, execId, false, callbackPath != null, storageKey);
        options.setExecutionPhaseTracker(phase);
        options.setConsumerCode(context.consumerCode());
        options.setExecutionTenantId(context.tenantId());
        options.setEnvironmentCode(context.environmentCode());
        YcDebugResultVO raw;
        try {
            raw = executeService.execute(request, options);
        } catch (RuntimeException failure) {
            if (storageKey != null && phase.isNotStarted()) {
                IdempotencyRecord failed = pendingRecord(traceId, execId, request.getChainName());
                failed.setStatus(YcBizExecuteResultVO.FAILED);
                failed.setSuccess(false);
                failed.setMessage("业务未开始，执行准备失败");
                try {
                    idempotencyStore.complete(storageKey, failed, ttl);
                } catch (RuntimeException completionFailure) {
                    failure.addSuppressed(completionFailure);
                }
            }
            throw failure;
        }
        if (callbackPath != null) {
            try {
                callbackDispatcher.dispatch(
                        CallbackDeliverySource.SYNC,
                        context,
                        callbackPath,
                        toPayload(raw, execId, request.getChainName(), rawIdempotencyKey),
                        execId);
            } catch (RuntimeException failure) {
                if (storageKey != null) {
                    try {
                        idempotencyStore.complete(
                                storageKey,
                                callbackFailureRecord(raw, execId, request.getChainName()),
                                ttl);
                    } catch (RuntimeException completionFailure) {
                        failure.addSuppressed(completionFailure);
                    }
                }
                throw failure;
            }
        }
        if (storageKey != null) {
            try {
                idempotencyStore.complete(
                        storageKey,
                        toFinalRecord(raw, execId, request.getChainName()),
                        ttl);
            } catch (RuntimeException completionFailure) {
                String fallback = handleIdempotencyUnavailable(storageKey, completionFailure);
                if (fallback == null) {
                    idempotencyBypassed = true;
                }
            }
        }
        return new SyncExecutionResult(mapResult(raw, execId, false), idempotencyBypassed);
    }

    private record SyncExecutionResult(
            YcBizExecuteResultVO result,
            boolean idempotencyBypassed) {
    }

    private static YcExecuteOptions buildOptions(
            String traceId,
            Long execId,
            boolean async,
            boolean callbackRequested,
            String storageKey) {
        return YcExecuteOptions.builder()
                .executeMode(EXECUTE_MODE)
                .preassignedTraceId(traceId)
                .preassignedExecId(execId)
                .asyncFlag(async)
                .callbackRequested(callbackRequested)
                .idempotencyKey(storageKey)
                .returnFailureVo(true)
                .build();
    }

    private String handleIdempotencyUnavailable(String key, RuntimeException cause) {
        if (cause instanceof EnginePlatformException decision) {
            throw decision;
        }
        if (properties.getIdempotency().isFailOpen()) {
            log.warn("webhook idempotency fail-open keyRef={}",
                    WebhookIdempotencyKey.reference(key), cause);
            return null;
        }
        throw new EnginePlatformException(
                EngineErrorCode.REGISTRY_UNAVAILABLE,
                "幂等服务不可用，请稍后重试",
                cause);
    }

    private static String newTraceId() {
        return TraceIdUtil.newTraceId();
    }

    private static IdempotencyRecord pendingRecord(
            String traceId, Long execId, String chainName) {
        IdempotencyRecord record = new IdempotencyRecord();
        record.setTraceId(traceId);
        record.setExecId(execId);
        record.setStatus(YcBizExecuteResultVO.ACCEPTED);
        record.setSuccess(null);
        record.setMessage("已受理");
        record.setChainName(chainName);
        return record;
    }

    private static IdempotencyRecord toFinalRecord(
            YcDebugResultVO raw, Long execId, String chainName) {
        boolean success = raw != null && Boolean.TRUE.equals(raw.getSuccess());
        IdempotencyRecord record = new IdempotencyRecord();
        record.setTraceId(raw != null ? raw.getTraceId() : null);
        record.setExecId(execId);
        record.setStatus(success
                ? YcBizExecuteResultVO.SUCCESS : YcBizExecuteResultVO.FAILED);
        record.setSuccess(success);
        record.setMessage(raw != null ? raw.getMessage() : null);
        record.setDurationMs(raw != null ? raw.getDurationMs() : null);
        record.setChainName(chainName);
        return record;
    }

    private static IdempotencyRecord callbackFailureRecord(
            YcDebugResultVO raw, Long execId, String chainName) {
        IdempotencyRecord record = toFinalRecord(raw, execId, chainName);
        record.setStatus(YcBizExecuteResultVO.INDETERMINATE);
        record.setSuccess(null);
        record.setMessage("业务已执行，回调入队失败，请按 traceId 对账");
        return record;
    }

    private static CallbackPayload toPayload(
            YcDebugResultVO raw,
            Long execId,
            String chainName,
            String rawIdempotencyKey) {
        boolean success = raw != null && Boolean.TRUE.equals(raw.getSuccess());
        CallbackPayload payload = new CallbackPayload();
        payload.setTraceId(raw != null ? raw.getTraceId() : null);
        payload.setChainVersion(raw != null ? raw.getChainVersion() : null);
        payload.setCompiledHash(raw != null ? raw.getCompiledHash() : null);
        payload.setExecId(execId);
        payload.setChainName(chainName);
        payload.setSuccess(success);
        payload.setStatus(success
                ? YcBizExecuteResultVO.SUCCESS : YcBizExecuteResultVO.FAILED);
        payload.setDurationMs(raw != null ? raw.getDurationMs() : null);
        payload.setMessage(raw != null ? raw.getMessage() : null);
        payload.setData(raw != null ? raw.getData() : null);
        if (!success && raw != null) {
            payload.setErrorMsg(raw.getMessage());
        }
        payload.setIdempotencyKey(rawIdempotencyKey);
        return payload;
    }

    private static YcBizExecuteResultVO mapResult(
            YcDebugResultVO raw, Long execId, boolean replay) {
        boolean success = raw != null && Boolean.TRUE.equals(raw.getSuccess());
        YcBizExecuteResultVO result = new YcBizExecuteResultVO();
        result.setTraceId(raw != null ? raw.getTraceId() : null);
        result.setChainCode(raw != null ? raw.getChainCode() : null);
        result.setChainVersion(raw != null ? raw.getChainVersion() : null);
        result.setCompiledHash(raw != null ? raw.getCompiledHash() : null);
        result.setTraceStatus(raw != null ? raw.getTraceStatus() : null);
        result.setLastEventSequence(raw != null ? raw.getLastEventSequence() : null);
        result.setExecutionStatus(raw != null ? raw.getExecutionStatus() : null);
        result.setExecId(execId != null ? String.valueOf(execId) : null);
        result.setStatus(success
                ? YcBizExecuteResultVO.SUCCESS : YcBizExecuteResultVO.FAILED);
        result.setSuccess(success);
        result.setDurationMs(raw != null ? raw.getDurationMs() : null);
        result.setMessage(raw != null ? raw.getMessage() : null);
        result.setData(raw != null ? raw.getData() : null);
        result.setSteps(raw != null ? raw.getSteps() : null);
        result.setIdempotentReplay(replay);
        return result;
    }

    private static YcBizExecuteResultVO mapAsyncJob(AsyncExecutionJobView job) {
        YcBizExecuteResultVO result = new YcBizExecuteResultVO();
        result.setTraceId(job.traceId());
        result.setExecId(job.execId() != null ? String.valueOf(job.execId()) : null);
        result.setStatus(switch (job.status()) {
            case QUEUED, RUNNING -> YcBizExecuteResultVO.ACCEPTED;
            case SUCCEEDED -> YcBizExecuteResultVO.SUCCESS;
            case FAILED -> YcBizExecuteResultVO.FAILED;
            case INDETERMINATE -> YcBizExecuteResultVO.INDETERMINATE;
            case CANCELLED -> YcBizExecuteResultVO.CANCELLED;
        });
        result.setSuccess(job.success());
        result.setDurationMs(job.durationMs());
        result.setMessage(job.message());
        result.setIdempotentReplay(job.idempotentReplay());
        return result;
    }

    private static YcBizExecuteResultVO toReplayVo(IdempotencyRecord existing) {
        if (StringUtils.isBlank(existing.getStatus())) {
            throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE,
                    "幂等记录状态缺失，请检查存储快照");
        }
        YcBizExecuteResultVO result = new YcBizExecuteResultVO();
        result.setTraceId(existing.getTraceId());
        result.setExecId(existing.getExecId() != null
                ? String.valueOf(existing.getExecId()) : null);
        result.setStatus(existing.getStatus());
        result.setSuccess(existing.getSuccess());
        result.setDurationMs(existing.getDurationMs());
        result.setMessage(existing.getMessage());
        result.setIdempotentReplay(true);
        return result;
    }
}
