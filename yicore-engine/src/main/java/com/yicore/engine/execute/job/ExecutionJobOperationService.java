/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.domain.vo.YcExecutionJobVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

@Service
public class ExecutionJobOperationService {

    private final YcExecutionJobMapper mapper;
    private final ExecutionProperties properties;
    private final Clock clock;
    private final ResourceAccessService resourceAccess;
    private OperationalMetrics operationalMetrics;

    @Autowired
    public ExecutionJobOperationService(
            YcExecutionJobMapper mapper,
            ExecutionProperties properties, ResourceAccessService resourceAccess) {
        this(mapper, properties, Clock.systemUTC(), resourceAccess);
    }

    public ExecutionJobOperationService(
            YcExecutionJobMapper mapper,
            ExecutionProperties properties,
            Clock clock, ResourceAccessService resourceAccess) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.resourceAccess = Objects.requireNonNull(resourceAccess, "resourceAccess");
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    public YcExecutionJobVO query(Long execId) {
        return toView(requireJob(execId, "job:read"));
    }

    @Transactional(rollbackFor = Exception.class)
    public YcExecutionJobVO cancel(Long execId) {
        YcExecutionJob job = requireJob(execId, "job:manage");
        if (!ExecutionJobStatus.QUEUED.name().equals(job.getStatus())) {
            throw conflict("仅排队中的异步任务可以取消");
        }
        Instant now = clock.instant();
        if (mapper.cancelQueued(execId, now) != 1) {
            throw conflict("异步任务状态已变化，请刷新后重试");
        }
        job.setStatus(ExecutionJobStatus.CANCELLED.name());
        job.setCompletedAt(now);
        job.setUpdateTime(now);
        recordJobs("cancelled", 1);
        return toView(job);
    }

    @Transactional(rollbackFor = Exception.class)
    public YcExecutionJobVO requeueDeadLetter(Long execId) {
        ExecutionJobAdmission.lock(mapper);
        YcExecutionJob job = requireJob(execId, "job:manage");
        resourceAccess.requireByCode(Type.FLOW, job.getChainName(), "flow:execute");
        if (!ExecutionJobStatus.FAILED.name().equals(job.getStatus())
                || job.getDeadLetteredAt() == null) {
            throw conflict("仅死信异步任务可以重新入队");
        }
        ExecutionJobAdmission.checkCapacity(mapper, properties, job.getConsumerCode());
        Instant now = clock.instant();
        int maxAttempts = Math.max(1, properties.getAsync().getMaxAttempts());
        if (mapper.requeueDeadLetter(execId, maxAttempts, now) != 1) {
            throw conflict("异步任务状态已变化，请刷新后重试");
        }
        job.setStatus(ExecutionJobStatus.QUEUED.name());
        job.setAttemptCount(0);
        job.setMaxAttempts(maxAttempts);
        job.setNextAttemptAt(now);
        job.setLeaseOwner(null);
        job.setLeaseUntil(null);
        job.setFailureStage(null);
        job.setLastErrorCode(null);
        job.setLastErrorMessage(null);
        job.setDeadLetteredAt(null);
        job.setCompletedAt(null);
        job.setUpdateTime(now);
        recordJobs("retried", 1);
        return toView(job);
    }

    private YcExecutionJob requireJob(Long execId, String permission) {
        if (execId == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "execId 不能为空");
        }
        YcExecutionJob job = mapper.selectByExecId(execId);
        if (job == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND, "异步任务不存在: " + execId);
        }
        com.yicore.common.security.TenantGuard.require(job.getTenantId());
        resourceAccess.requireByCode(Type.FLOW, job.getChainName(), permission);
        return job;
    }

    private static YcExecutionJobVO toView(YcExecutionJob job) {
        return new YcExecutionJobVO(
                job.getExecId() != null ? String.valueOf(job.getExecId()) : null,
                job.getTraceId(),
                job.getChainName(),
                job.getStatus(),
                value(job.getAttemptCount()),
                value(job.getMaxAttempts()),
                job.getNextAttemptAt(),
                job.getLeaseUntil(),
                job.getFailureStage(),
                job.getLastErrorCode(),
                job.getLastErrorMessage() == null ? null : "任务执行失败，请凭轨迹编号联系有权限的开发人员",
                job.getDeadLetteredAt() != null,
                job.getDeadLetteredAt(),
                job.getStartedAt(),
                job.getCompletedAt(),
                job.getCreateTime(),
                job.getUpdateTime());
    }

    private static int value(Integer value) {
        return value != null ? value : 0;
    }

    private static EnginePlatformException conflict(String message) {
        return new EnginePlatformException(
                EngineErrorCode.CONCURRENT_MODIFICATION, message);
    }

    private void recordJobs(String outcome, long count) {
        if (operationalMetrics != null) {
            operationalMetrics.recordExecutionJobs(outcome, count);
        }
    }
}
