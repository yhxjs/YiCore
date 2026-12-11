/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.execute.ClaimLeaseOwner;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Objects;

@Service
/**
 * 异步执行任务的 DB 租约服务。
 *
 * <p>租约语义（调用方契约）：
 * <ul>
 *   <li>{@code claimNext}：SELECT ... FOR UPDATE 领取到期 QUEUED 任务并置 RUNNING，
 *       返回 null 表示当前无可领取任务；返回任务的 leaseOwner 是本次领取唯一身份，
 *       后续更新必须传递该身份，不得使用实例标识；</li>
 *   <li>{@code checkpointResult}：在租约期内写回中间结果；</li>
 *   <li>finish/requeue 返回 false 表示状态迁移被拒绝（租约已被接管或状态机不允许），
 *       调用方必须停止处理该任务，不得重试写入；</li>
 *   <li>租约过期由恢复服务接管：续约失败或心跳超时的任务会被重新入队或标 INDETERMINATE。</li>
 * </ul>
 */
public class AsyncExecutionLeaseService {

    private final YcExecutionJobMapper mapper;
    private final AsyncExecutionRecoveryService recovery;
    private final ExecutionJobStateMachine stateMachine = new ExecutionJobStateMachine();

    public AsyncExecutionLeaseService(YcExecutionJobMapper mapper, AsyncExecutionRecoveryService recovery) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.recovery = Objects.requireNonNull(recovery, "recovery");
    }

    @Transactional(rollbackFor = Exception.class)
    public YcExecutionJob claimNext(
            String owner,
            Instant now,
            Instant leaseUntil) {
        requireOwner(owner);
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(leaseUntil, "leaseUntil");
        YcExecutionJob candidate = mapper.selectNextDueForUpdate(now);
        if (candidate == null) {
            return null;
        }
        stateMachine.require(
                ExecutionJobStatus.valueOf(candidate.getStatus()),
                ExecutionJobStatus.RUNNING);
        String claimOwner = ClaimLeaseOwner.create(owner);
        if (mapper.markClaimed(candidate.getExecId(), claimOwner, leaseUntil, now) != 1) {
            return null;
        }
        candidate.setStatus(ExecutionJobStatus.RUNNING.name());
        candidate.setAttemptCount(Math.max(0, candidate.getAttemptCount()) + 1);
        candidate.setLeaseOwner(claimOwner);
        candidate.setLeaseUntil(leaseUntil);
        if (candidate.getStartedAt() == null) {
            candidate.setStartedAt(now);
        }
        return candidate;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean checkpointResult(
            Long execId,
            String owner,
            String resultCiphertext,
            Instant now) {
        return mapper.checkpointResult(execId, owner, resultCiphertext, now) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean renewOwnedLease(
            Long execId,
            String owner,
            Instant leaseUntil,
            Instant now) {
        requireOwner(owner);
        return mapper.renewOwnedLease(execId, owner, leaseUntil, now) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean requeueOwned(
            Long execId,
            String owner,
            Instant nextAttemptAt,
            ExecutionJobFailureStage failureStage,
            String errorCode,
            String errorMessage) {
        stateMachine.require(ExecutionJobStatus.RUNNING, ExecutionJobStatus.QUEUED);
        return mapper.requeueOwned(
                execId,
                owner,
                nextAttemptAt,
                failureStage != null ? failureStage.name() : null,
                errorCode,
                errorMessage) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean requeueRejectedClaim(
            Long execId,
            String owner,
            Instant nextAttemptAt,
            ExecutionJobFailureStage failureStage,
            String errorCode,
            String errorMessage) {
        stateMachine.require(ExecutionJobStatus.RUNNING, ExecutionJobStatus.QUEUED);
        return mapper.requeueRejectedClaim(
                execId,
                owner,
                nextAttemptAt,
                failureStage != null ? failureStage.name() : null,
                errorCode,
                errorMessage) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean finishOwned(
            Long execId,
            String owner,
            ExecutionJobStatus status,
            ExecutionJobFailureStage failureStage,
            String errorCode,
            String errorMessage,
            Instant deadLetteredAt,
            Instant completedAt) {
        if (status != ExecutionJobStatus.SUCCEEDED
                && status != ExecutionJobStatus.FAILED
                && status != ExecutionJobStatus.INDETERMINATE) {
            throw new IllegalArgumentException(
                    "worker terminal status must be SUCCEEDED, FAILED or INDETERMINATE");
        }
        stateMachine.require(ExecutionJobStatus.RUNNING, status);
        return mapper.finishOwned(
                execId,
                owner,
                status.name(),
                failureStage != null ? failureStage.name() : null,
                errorCode,
                errorMessage,
                deadLetteredAt,
                completedAt) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public RecoverySummary recoverExpired(Instant now) {
        Objects.requireNonNull(now, "now");
        int checkpointed = 0;
        int indeterminate = 0;
        int failed = 0;
        for (YcExecutionJob job : mapper.selectExhaustedExpiredForUpdate(now)) {
            if (job.getResultCiphertext() != null && !job.getResultCiphertext().isBlank()) {
                // 完整结果只恢复回调交付，不再消耗业务执行预算或重执行业务。
                if (requeueOwned(job.getExecId(), job.getLeaseOwner(), now,
                        ExecutionJobFailureStage.WORKER, "LEASE_EXPIRED", "worker lease expired")) {
                    checkpointed++;
                }
                continue;
            }
            AsyncExecutionRecoveryService.Recovery evidence = recovery.recover(job.getExecId(), job.getTraceId());
            if (evidence.state() == AsyncExecutionRecoveryService.RecoveryState.INDETERMINATE) {
                if (finishOwned(job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.INDETERMINATE,
                        ExecutionJobFailureStage.EXECUTION, "EXECUTION_OUTCOME_INDETERMINATE",
                        evidence.message(), null, now)) {
                    indeterminate++;
                }
            } else if (finishOwned(job.getExecId(), job.getLeaseOwner(), ExecutionJobStatus.FAILED,
                    ExecutionJobFailureStage.WORKER, "LEASE_EXPIRED", "worker lease expired", now, now)) {
                failed++;
            }
        }
        int requeued = mapper.recoverExpired(now, "worker lease expired");
        return new RecoverySummary(requeued, checkpointed, indeterminate, failed);
    }

    public record RecoverySummary(int requeued, int checkpointed, int indeterminate, int failed) {
        public int total() {
            return requeued + checkpointed + indeterminate + failed;
        }
    }

    private static void requireOwner(String owner) {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("owner cannot be blank");
        }
    }
}
