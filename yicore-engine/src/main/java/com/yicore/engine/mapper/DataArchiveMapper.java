/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.Instant;
import java.util.List;

@Mapper
public interface DataArchiveMapper {

    @Select("""
            SELECT id FROM yc_audit_log
            WHERE create_time < #{cutoff}
            ORDER BY create_time, id LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<Long> lockExpiredAuditLogs(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    @Insert("""
            <script>
            INSERT INTO yc_audit_log_archive (
                id, actor_id, actor_name, action_code, resource_type, resource_id,
                detail_json, tenant_id, create_time, terminal_at, archived_at
            )
            SELECT id, actor_id, actor_name, action_code, resource_type, resource_id,
                detail_json, tenant_id, create_time, create_time, #{archivedAt}
            FROM yc_audit_log WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    int archiveAuditLogs(@Param("ids") List<Long> ids, @Param("archivedAt") Instant archivedAt);

    @Delete("""
            <script>
            DELETE FROM yc_audit_log WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            AND create_time &lt; #{cutoff}
            </script>
            """)
    int deleteAuditLogs(@Param("ids") List<Long> ids, @Param("cutoff") Instant cutoff);

    @Select("SELECT MIN(create_time) FROM yc_audit_log")
    Instant selectOldestHotAuditLog();

    @Select("SELECT MIN(terminal_at) FROM yc_audit_log_archive")
    Instant selectOldestArchiveAuditLog();

    @Select("""
            SELECT s.id
            FROM yc_exec_log l
            JOIN yc_exec_step s ON s.exec_id = l.id
            WHERE l.success IS NOT NULL
              AND l.trace_status IN ('COMPLETE', 'INCOMPLETE')
              AND l.end_time IS NOT NULL
              AND l.end_time < #{cutoff}
            ORDER BY l.end_time, s.id
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<Long> lockExpiredExecutionSteps(@Param("cutoff") Instant cutoff,
                                         @Param("limit") int limit);

    @Insert("""
            <script>
            INSERT INTO yc_exec_step_archive (
                id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                event_type, attempt, chain_code, chain_version, detail_json, success,
                error_msg, start_time, end_time, duration_ms, context_snapshot,
                terminal_at, archived_at
            )
            SELECT
                s.id, s.exec_id, s.trace_id, s.step_order, s.node_id, s.node_name,
                s.node_type, s.event_type, s.attempt, s.chain_code, s.chain_version,
                s.detail_json, s.success, s.error_msg, s.start_time, s.end_time,
                s.duration_ms, s.context_snapshot, l.end_time, #{archivedAt}
            FROM yc_exec_step s
            JOIN yc_exec_log l ON l.id = s.exec_id
            WHERE s.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
            </script>
            """)
    int archiveExecutionSteps(@Param("ids") List<Long> ids,
                              @Param("archivedAt") Instant archivedAt);

    @Delete("""
            <script>
            DELETE s
            FROM yc_exec_step s
            JOIN yc_exec_log l ON l.id = s.exec_id
            WHERE s.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
              AND l.success IS NOT NULL
              AND l.trace_status IN ('COMPLETE', 'INCOMPLETE')
              AND l.end_time IS NOT NULL
              AND l.end_time &lt; #{cutoff}
            </script>
            """)
    int deleteExecutionSteps(@Param("ids") List<Long> ids,
                             @Param("cutoff") Instant cutoff);

    @Select("""
            SELECT delivery_id
            FROM yc_callback_delivery
            WHERE status IN ('DELIVERED', 'DEAD_LETTER')
              AND completed_at IS NOT NULL
              AND completed_at < #{cutoff}
              AND lease_owner IS NULL
              AND lease_until IS NULL
            ORDER BY completed_at, delivery_id
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<Long> lockExpiredCallbackDeliveries(@Param("cutoff") Instant cutoff,
                                              @Param("limit") int limit);

    @Insert("""
            <script>
            INSERT INTO yc_callback_delivery_archive (
                delivery_id, exec_id, trace_id, source, event_type, consumer_code,
                callback_path, delivery_key, payload_ciphertext, status, attempt_count,
                max_attempts, next_attempt_at, lease_owner, lease_until, last_http_status,
                last_error_code, last_error_message, first_attempt_at, completed_at,
                dead_lettered_at, create_time, update_time, terminal_at, archived_at
            )
            SELECT
                d.delivery_id, d.exec_id, d.trace_id, d.source, d.event_type,
                d.consumer_code, d.callback_path, d.delivery_key, d.payload_ciphertext,
                d.status, d.attempt_count, d.max_attempts, d.next_attempt_at,
                d.lease_owner, d.lease_until, d.last_http_status, d.last_error_code,
                d.last_error_message, d.first_attempt_at, d.completed_at,
                d.dead_lettered_at, d.create_time, d.update_time, d.completed_at,
                #{archivedAt}
            FROM yc_callback_delivery d
            WHERE d.delivery_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
            </script>
            """)
    int archiveCallbackDeliveries(@Param("ids") List<Long> ids,
                                  @Param("archivedAt") Instant archivedAt);

    @Delete("""
            <script>
            DELETE FROM yc_callback_delivery
            WHERE delivery_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
              AND status IN ('DELIVERED', 'DEAD_LETTER')
              AND completed_at IS NOT NULL
              AND completed_at &lt; #{cutoff}
              AND lease_owner IS NULL
              AND lease_until IS NULL
            </script>
            """)
    int deleteCallbackDeliveries(@Param("ids") List<Long> ids,
                                 @Param("cutoff") Instant cutoff);

    @Select("""
            SELECT exec_id
            FROM yc_execution_job
            WHERE status IN ('SUCCEEDED', 'FAILED', 'INDETERMINATE', 'CANCELLED')
              AND completed_at IS NOT NULL
              AND completed_at < #{cutoff}
              AND lease_owner IS NULL
              AND lease_until IS NULL
            ORDER BY completed_at, exec_id
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<Long> lockExpiredExecutionJobs(@Param("cutoff") Instant cutoff,
                                        @Param("limit") int limit);

    @Insert("""
            <script>
            INSERT INTO yc_execution_job_archive (
                exec_id, trace_id, consumer_code, chain_name, environment_code, dedup_key, tenant_id,
                payload_ciphertext, result_ciphertext, status, attempt_count,
                max_attempts, next_attempt_at, lease_owner, lease_until, failure_stage,
                last_error_code, last_error_message, dead_lettered_at, started_at,
                completed_at, create_time, update_time, terminal_at, archived_at
            )
            SELECT
                j.exec_id, j.trace_id, j.consumer_code, j.chain_name, j.environment_code, j.dedup_key, j.tenant_id,
                j.payload_ciphertext, j.result_ciphertext, j.status, j.attempt_count,
                j.max_attempts, j.next_attempt_at, j.lease_owner, j.lease_until,
                j.failure_stage, j.last_error_code, j.last_error_message,
                j.dead_lettered_at, j.started_at, j.completed_at, j.create_time,
                j.update_time, j.completed_at, #{archivedAt}
            FROM yc_execution_job j
            WHERE j.exec_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
            </script>
            """)
    int archiveExecutionJobs(@Param("ids") List<Long> ids,
                             @Param("archivedAt") Instant archivedAt);

    @Delete("""
            <script>
            DELETE FROM yc_execution_job
            WHERE exec_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
              AND status IN ('SUCCEEDED', 'FAILED', 'INDETERMINATE', 'CANCELLED')
              AND completed_at IS NOT NULL
              AND completed_at &lt; #{cutoff}
              AND lease_owner IS NULL
              AND lease_until IS NULL
            </script>
            """)
    int deleteExecutionJobs(@Param("ids") List<Long> ids,
                            @Param("cutoff") Instant cutoff);

    @Select("""
            SELECT l.id
            FROM yc_exec_log l
            WHERE l.success IS NOT NULL
              AND l.trace_status IN ('COMPLETE', 'INCOMPLETE')
              AND l.end_time IS NOT NULL
              AND l.end_time < #{cutoff}
              AND NOT EXISTS (SELECT 1 FROM yc_exec_step s WHERE s.exec_id = l.id)
              AND NOT EXISTS (SELECT 1 FROM yc_execution_job j WHERE j.exec_id = l.id)
              AND NOT EXISTS (SELECT 1 FROM yc_callback_delivery d WHERE d.exec_id = l.id)
            ORDER BY l.end_time, l.id
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<Long> lockExpiredExecutionLogs(@Param("cutoff") Instant cutoff,
                                        @Param("limit") int limit);

    @Insert("""
            <script>
            INSERT INTO yc_exec_log_archive (
                id, trace_id, chain_name, chain_version, compiled_hash, trace_status, tenant_id,
                last_event_sequence, execute_mode, environment_code, request_id, idempotency_key,
                async_flag, callback_url, callback_status, callback_attempts,
                operator_id, operator_name, request_json, response_json, success,
                error_msg, error_stack, start_time, end_time, duration_ms, create_time,
                terminal_at, archived_at
            )
            SELECT
                l.id, l.trace_id, l.chain_name, l.chain_version, l.compiled_hash,
                l.trace_status, l.tenant_id, l.last_event_sequence, l.execute_mode, l.environment_code, l.request_id,
                l.idempotency_key, l.async_flag, l.callback_url, l.callback_status,
                l.callback_attempts, l.operator_id, l.operator_name, l.request_json,
                l.response_json, l.success, l.error_msg, l.error_stack, l.start_time,
                l.end_time, l.duration_ms, l.create_time, l.end_time, #{archivedAt}
            FROM yc_exec_log l
            WHERE l.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
            </script>
            """)
    int archiveExecutionLogs(@Param("ids") List<Long> ids,
                             @Param("archivedAt") Instant archivedAt);

    @Delete("""
            <script>
            DELETE l
            FROM yc_exec_log l
            WHERE l.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
              AND l.success IS NOT NULL
              AND l.trace_status IN ('COMPLETE', 'INCOMPLETE')
              AND l.end_time IS NOT NULL
              AND l.end_time &lt; #{cutoff}
              AND NOT EXISTS (SELECT 1 FROM yc_exec_step s WHERE s.exec_id = l.id)
              AND NOT EXISTS (SELECT 1 FROM yc_execution_job j WHERE j.exec_id = l.id)
              AND NOT EXISTS (SELECT 1 FROM yc_callback_delivery d WHERE d.exec_id = l.id)
            </script>
            """)
    int deleteExecutionLogs(@Param("ids") List<Long> ids,
                            @Param("cutoff") Instant cutoff);

    @Select("""
            SELECT MIN(l.end_time)
            FROM yc_exec_log l
            WHERE l.success IS NOT NULL
              AND l.trace_status IN ('COMPLETE', 'INCOMPLETE')
              AND l.end_time IS NOT NULL
              AND EXISTS (SELECT 1 FROM yc_exec_step s WHERE s.exec_id = l.id)
            """)
    Instant selectOldestHotExecutionStep();

    @Select("SELECT MIN(terminal_at) FROM yc_exec_step_archive")
    Instant selectOldestArchiveExecutionStep();

    @Select("""
            SELECT MIN(completed_at)
            FROM yc_callback_delivery
            WHERE status IN ('DELIVERED', 'DEAD_LETTER')
              AND completed_at IS NOT NULL
            """)
    Instant selectOldestHotCallbackDelivery();

    @Select("SELECT MIN(terminal_at) FROM yc_callback_delivery_archive")
    Instant selectOldestArchiveCallbackDelivery();

    @Select("""
            SELECT MIN(completed_at)
            FROM yc_execution_job
            WHERE status IN ('SUCCEEDED', 'FAILED', 'INDETERMINATE', 'CANCELLED')
              AND completed_at IS NOT NULL
            """)
    Instant selectOldestHotExecutionJob();

    @Select("SELECT MIN(terminal_at) FROM yc_execution_job_archive")
    Instant selectOldestArchiveExecutionJob();

    @Select("""
            SELECT MIN(end_time)
            FROM yc_exec_log
            WHERE success IS NOT NULL
              AND trace_status IN ('COMPLETE', 'INCOMPLETE')
              AND end_time IS NOT NULL
            """)
    Instant selectOldestHotExecutionLog();

    @Select("SELECT MIN(terminal_at) FROM yc_exec_log_archive")
    Instant selectOldestArchiveExecutionLog();
}
