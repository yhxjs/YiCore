/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import cn.hutool.core.util.IdUtil;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.YcIdempotencyStore;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.common.web.TraceIdUtil;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

@Service
public class AsyncExecutionJobService {

    private final YcExecutionJobMapper mapper;
    private final AsyncExecutionPayloadCodec codec;
    private final ExecutionProperties properties;
    private final Clock clock;
    private final YcIdempotencyStore idempotencyStore;
    private OperationalMetrics operationalMetrics;
    private com.yicore.engine.security.ExecutionAdmission admission;
    @Autowired
    public void setAdmission(com.yicore.engine.security.ExecutionAdmission admission) { this.admission = admission; }

    @Autowired
    public AsyncExecutionJobService(
            YcExecutionJobMapper mapper,
            AsyncExecutionPayloadCodec codec,
            ExecutionProperties properties,
            YcIdempotencyStore idempotencyStore) {
        this(mapper, codec, properties, idempotencyStore, Clock.systemUTC());
    }

    AsyncExecutionJobService(
            YcExecutionJobMapper mapper,
            AsyncExecutionPayloadCodec codec,
            ExecutionProperties properties,
            YcIdempotencyStore idempotencyStore,
            Clock clock) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore, "idempotencyStore");
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    @Transactional(rollbackFor = Exception.class)
    public AsyncExecutionJobView enqueue(AsyncExecutionEnvelope envelope) {
        Objects.requireNonNull(envelope, "envelope");
        {
            admission.lockFlowTenant(envelope.chainName());
            admission.requireTenant(envelope.chainName(), envelope.tenantId());
            admission.requireConsumer(envelope.consumerCode(), envelope.chainName(), envelope.environmentCode());
            var pin = admission.deployedVersion(envelope.chainName(), envelope.environmentCode());
            envelope = new AsyncExecutionEnvelope(envelope.chainName(), envelope.params(), envelope.rawIdempotencyKey(), envelope.storageIdempotencyKey(),
                    envelope.callbackPath(), envelope.consumerCode(), envelope.cryptoSuite(), envelope.ownKeyFingerprint(), envelope.authenticatedAt(), pin.version(), pin.hash(), envelope.tenantId(), envelope.environmentCode());
        }
        String dedupKey = envelope.storageIdempotencyKey();
        try {
            YcExecutionJob existing = findExisting(dedupKey);
            if (existing != null) {
                return toView(existing, true);
            }

            ExecutionJobAdmission.lock(mapper);
            existing = dedupKey == null ? null : mapper.selectByDedupKeyCurrent(dedupKey);
            if (existing != null) {
                return toView(existing, true);
            }
            if (dedupKey != null && idempotencyStore.getForAdmission(dedupKey) != null) {
                throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                        "该幂等键已用于同步执行，请保持原执行模式");
            }
            ExecutionJobAdmission.checkCapacity(mapper, properties, envelope.consumerCode());

            Instant now = clock.instant();
            YcExecutionJob job = new YcExecutionJob();
            job.setExecId(IdUtil.getSnowflakeNextId());
            job.setTenantId(admission.flowTenant(envelope.chainName()));
            job.setTraceId(TraceIdUtil.newTraceId());
            job.setConsumerCode(envelope.consumerCode());
            job.setChainName(envelope.chainName());
            job.setEnvironmentCode(envelope.environmentCode());
            job.setDedupKey(dedupKey);
            job.setPayloadCiphertext(codec.encryptEnvelope(envelope));
            job.setStatus(ExecutionJobStatus.QUEUED.name());
            job.setAttemptCount(0);
            job.setMaxAttempts(Math.max(1, properties.getAsync().getMaxAttempts()));
            job.setNextAttemptAt(now);
            job.setCreateTime(now);
            job.setUpdateTime(now);
            if (mapper.insertQueued(job) != 1) {
                throw persistenceFailure("异步任务未写入 Outbox", null);
            }
            recordJobs("accepted", 1);
            return toView(job, false);
        } catch (DuplicateKeyException duplicate) {
            // The initial consistent read may have pinned an older MySQL snapshot.
            YcExecutionJob existing = dedupKey == null ? null : mapper.selectByDedupKeyCurrent(dedupKey);
            if (existing != null) {
                return toView(existing, true);
            }
            throw persistenceFailure("异步任务唯一键冲突", duplicate);
        } catch (EnginePlatformException exception) {
            if (exception.code() == EngineErrorCode.EXECUTION_CAPACITY_EXCEEDED) {
                recordJobs("rejected", 1);
            }
            throw exception;
        } catch (RuntimeException exception) {
            throw persistenceFailure("异步任务受理失败", exception);
        }
    }

    private YcExecutionJob findExisting(String dedupKey) {
        return dedupKey == null ? null : mapper.selectByDedupKey(dedupKey);
    }

    private AsyncExecutionJobView toView(YcExecutionJob job, boolean replay) {
        ExecutionJobStatus status;
        try {
            status = ExecutionJobStatus.valueOf(job.getStatus());
        } catch (RuntimeException exception) {
            throw persistenceFailure("异步任务状态无效", exception);
        }
        YcDebugResultVO result = StringUtils.isBlank(job.getResultCiphertext())
                ? null : codec.decryptResult(job.getResultCiphertext());
        Boolean success = result != null ? result.getSuccess() : switch (status) {
            case SUCCEEDED -> Boolean.TRUE;
            case FAILED, CANCELLED -> Boolean.FALSE;
            case QUEUED, RUNNING, INDETERMINATE -> null;
        };
        Long durationMs = result != null ? result.getDurationMs() : null;
        String message = result != null ? result.getMessage()
                : StringUtils.defaultIfBlank(job.getLastErrorMessage(), defaultMessage(status));
        return new AsyncExecutionJobView(
                job.getExecId(),
                job.getTraceId(),
                status,
                success,
                durationMs,
                message,
                replay);
    }

    private static String defaultMessage(ExecutionJobStatus status) {
        return switch (status) {
            case QUEUED, RUNNING -> "已受理";
            case SUCCEEDED -> "执行成功";
            case FAILED -> "执行失败";
            case INDETERMINATE -> "执行结果待人工对账";
            case CANCELLED -> "已取消";
        };
    }

    private static EnginePlatformException persistenceFailure(
            String message, Throwable cause) {
        return new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, message, cause);
    }

    private void recordJobs(String outcome, long count) {
        if (operationalMetrics != null) {
            operationalMetrics.recordExecutionJobs(outcome, count);
        }
    }
}
