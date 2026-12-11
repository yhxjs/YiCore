/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcExecutionJob;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;

public interface YcExecutionJobMapper extends BaseMapper<YcExecutionJob> {

    @Select("SELECT id FROM yc_execution_admission WHERE id = 1 FOR UPDATE")
    Integer lockAdmission();

    /** Current reads avoid a stale snapshot after waiting for the admission mutex. */
    @Select("""
            SELECT COUNT(*) FROM yc_execution_job
            WHERE status IN ('QUEUED', 'RUNNING') FOR SHARE
            """)
    long countPendingForAdmission();

    @Select("""
            SELECT COUNT(*) FROM yc_execution_job
            WHERE status IN ('QUEUED', 'RUNNING') AND consumer_code = #{consumerCode} FOR SHARE
            """)
    long countConsumerPendingForAdmission(@Param("consumerCode") String consumerCode);

    @Insert("""
            INSERT INTO yc_execution_job (
                exec_id, trace_id, consumer_code, chain_name, environment_code, dedup_key, tenant_id,
                payload_ciphertext, status, attempt_count, max_attempts,
                next_attempt_at, create_time, update_time
            ) VALUES (
                #{job.execId}, #{job.traceId}, #{job.consumerCode}, #{job.chainName},
                #{job.environmentCode}, #{job.dedupKey}, #{job.tenantId}, #{job.payloadCiphertext}, #{job.status},
                #{job.attemptCount}, #{job.maxAttempts}, #{job.nextAttemptAt},
                #{job.createTime}, #{job.updateTime}
            )
            """)
    int insertQueued(@Param("job") YcExecutionJob job);

    @Select("SELECT * FROM yc_execution_job WHERE exec_id = #{execId} LIMIT 1")
    YcExecutionJob selectByExecId(@Param("execId") Long execId);

    @Select("SELECT * FROM yc_execution_job WHERE dedup_key = #{dedupKey} LIMIT 1")
    YcExecutionJob selectByDedupKey(@Param("dedupKey") String dedupKey);

    /** Duplicate-key recovery must see the committed winner, even in REPEATABLE READ. */
    @Select("SELECT * FROM yc_execution_job WHERE dedup_key = #{dedupKey} LIMIT 1 FOR SHARE")
    YcExecutionJob selectByDedupKeyCurrent(@Param("dedupKey") String dedupKey);

    @Select("""
            SELECT *
            FROM yc_execution_job
            WHERE status = 'QUEUED'
              AND next_attempt_at <= #{now}
            ORDER BY next_attempt_at, exec_id
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """)
    YcExecutionJob selectNextDueForUpdate(@Param("now") Instant now);

    @Update("""
            UPDATE yc_execution_job
            SET status = 'RUNNING',
                attempt_count = attempt_count + 1,
                lease_owner = #{owner},
                lease_until = #{leaseUntil},
                started_at = COALESCE(started_at, #{now}),
                completed_at = NULL,
                update_time = #{now}
            WHERE exec_id = #{execId}
              AND status = 'QUEUED'
              AND next_attempt_at <= #{now}
            """)
    int markClaimed(@Param("execId") Long execId,
                    @Param("owner") String owner,
                    @Param("leaseUntil") Instant leaseUntil,
                    @Param("now") Instant now);

    @Update("""
            UPDATE yc_execution_job
            SET result_ciphertext = #{resultCiphertext},
                update_time = #{now}
            WHERE exec_id = #{execId}
              AND status = 'RUNNING'
              AND lease_owner = #{owner}
            """)
    int checkpointResult(@Param("execId") Long execId,
                         @Param("owner") String owner,
                         @Param("resultCiphertext") String resultCiphertext,
                         @Param("now") Instant now);

    @Update("""
            UPDATE yc_execution_job
            SET lease_until = #{leaseUntil},
                update_time = #{now}
            WHERE exec_id = #{execId}
              AND status = 'RUNNING'
              AND lease_owner = #{owner}
            """)
    int renewOwnedLease(@Param("execId") Long execId,
                        @Param("owner") String owner,
                        @Param("leaseUntil") Instant leaseUntil,
                        @Param("now") Instant now);

    @Update("""
            UPDATE yc_execution_job
            SET status = 'QUEUED',
                attempt_count = GREATEST(attempt_count - 1, 0),
                next_attempt_at = #{nextAttemptAt},
                lease_owner = NULL,
                lease_until = NULL,
                failure_stage = #{failureStage},
                last_error_code = #{errorCode},
                last_error_message = #{errorMessage},
                update_time = CURRENT_TIMESTAMP(6)
            WHERE exec_id = #{execId}
              AND status = 'RUNNING'
              AND lease_owner = #{owner}
            """)
    int requeueRejectedClaim(@Param("execId") Long execId,
                             @Param("owner") String owner,
                             @Param("nextAttemptAt") Instant nextAttemptAt,
                             @Param("failureStage") String failureStage,
                             @Param("errorCode") String errorCode,
                             @Param("errorMessage") String errorMessage);

    @Update("""
            UPDATE yc_execution_job
            SET status = 'QUEUED',
                next_attempt_at = #{nextAttemptAt},
                lease_owner = NULL,
                lease_until = NULL,
                failure_stage = #{failureStage},
                last_error_code = #{errorCode},
                last_error_message = #{errorMessage},
                update_time = CURRENT_TIMESTAMP(6)
            WHERE exec_id = #{execId}
              AND status = 'RUNNING'
              AND lease_owner = #{owner}
            """)
    int requeueOwned(@Param("execId") Long execId,
                     @Param("owner") String owner,
                     @Param("nextAttemptAt") Instant nextAttemptAt,
                     @Param("failureStage") String failureStage,
                     @Param("errorCode") String errorCode,
                     @Param("errorMessage") String errorMessage);

    @Update("""
            UPDATE yc_execution_job
            SET status = #{status},
                lease_owner = NULL,
                lease_until = NULL,
                failure_stage = #{failureStage},
                last_error_code = #{errorCode},
                last_error_message = #{errorMessage},
                dead_lettered_at = #{deadLetteredAt},
                completed_at = #{completedAt},
                update_time = #{completedAt}
            WHERE exec_id = #{execId}
              AND status = 'RUNNING'
              AND lease_owner = #{owner}
            """)
    int finishOwned(@Param("execId") Long execId,
                    @Param("owner") String owner,
                    @Param("status") String status,
                    @Param("failureStage") String failureStage,
                    @Param("errorCode") String errorCode,
                    @Param("errorMessage") String errorMessage,
                    @Param("deadLetteredAt") Instant deadLetteredAt,
                    @Param("completedAt") Instant completedAt);

    @Update("""
            UPDATE yc_execution_job
            SET status = 'CANCELLED',
                completed_at = #{completedAt},
                update_time = #{completedAt}
            WHERE exec_id = #{execId}
              AND status = 'QUEUED'
            """)
    int cancelQueued(@Param("execId") Long execId,
                     @Param("completedAt") Instant completedAt);

    /** Requeues jobs with remaining attempts; exhausted jobs require result-aware recovery. */
    @Update("""
            UPDATE yc_execution_job
            SET status = 'QUEUED',
                next_attempt_at = #{now},
                lease_owner = NULL,
                lease_until = NULL,
                failure_stage = 'WORKER',
                last_error_code = 'LEASE_EXPIRED',
                last_error_message = #{errorMessage},
                update_time = #{now}
            WHERE status = 'RUNNING'
              AND lease_until < #{now}
              AND attempt_count < max_attempts
            """)
    int recoverExpired(@Param("now") Instant now,
                       @Param("errorMessage") String errorMessage);

    /** Locks a bounded batch so recovery can inspect checkpoints before assigning a terminal state. */
    @Select("""
            SELECT * FROM yc_execution_job
            WHERE status = 'RUNNING'
              AND lease_until < #{now}
              AND attempt_count >= max_attempts
            ORDER BY lease_until, exec_id
            LIMIT 100
            FOR UPDATE SKIP LOCKED
            """)
    List<YcExecutionJob> selectExhaustedExpiredForUpdate(@Param("now") Instant now);

    @Update("""
            UPDATE yc_execution_job
            SET status = 'QUEUED',
                attempt_count = 0,
                max_attempts = #{maxAttempts},
                next_attempt_at = #{nextAttemptAt},
                lease_owner = NULL,
                lease_until = NULL,
                failure_stage = NULL,
                last_error_code = NULL,
                last_error_message = NULL,
                dead_lettered_at = NULL,
                completed_at = NULL,
                update_time = #{nextAttemptAt}
            WHERE exec_id = #{execId}
              AND status = 'FAILED'
              AND dead_lettered_at IS NOT NULL
            """)
    int requeueDeadLetter(@Param("execId") Long execId,
                          @Param("maxAttempts") int maxAttempts,
                          @Param("nextAttemptAt") Instant nextAttemptAt);

    @Select("""
            SELECT COUNT(*) FROM yc_execution_job
            WHERE status = 'QUEUED' AND next_attempt_at <= #{now}
            """)
    long countDue(@Param("now") Instant now);

    @Select("""
            SELECT COUNT(*) FROM yc_execution_job
            WHERE status = 'RUNNING' AND lease_until < #{now}
            """)
    long countExpiredLeases(@Param("now") Instant now);
}
