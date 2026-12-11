/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.yicore.engine.execute.IdempotencyRecord;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 同步 Webhook 幂等的 DB 后端（Redis 关闭形态）。
 *
 * <p>storageKey 为 SHA-256 hex（CHAR(64)）；存活判定统一以
 * {@code expires_at > NOW()} 为准，过期行可原子复用，也由定时清理删除。</p>
 */
public interface YcWebhookIdempotencyMapper {

    @Select("SELECT trace_id, exec_id, status, success, message, duration_ms, chain_name "
            + "FROM yc_webhook_idempotency "
            + "WHERE idempotency_key = #{key} AND expires_at > NOW()")
    IdempotencyRecord selectLive(@Param("key") String key);

    /** Admission may follow an older repeatable-read snapshot: use a current read under its mutex. */
    @Select("SELECT trace_id, exec_id, status, success, message, duration_ms, chain_name "
            + "FROM yc_webhook_idempotency "
            + "WHERE idempotency_key = #{key} AND expires_at > NOW() FOR SHARE")
    IdempotencyRecord selectLiveCurrent(@Param("key") String key);

    /**
     * 插入不存在的 key；并发下由 PRIMARY KEY 判定赢家。
     * 已过期行先通过 {@link #replaceExpired} 条件更新复用。
     */
    @Insert("INSERT INTO yc_webhook_idempotency "
            + "(idempotency_key, trace_id, exec_id, status, success, message, duration_ms, chain_name, expires_at, update_time) "
            + "VALUES (#{key}, #{record.traceId}, #{record.execId}, #{record.status}, #{record.success}, "
            + "#{record.message}, #{record.durationMs}, #{record.chainName}, "
            + "DATE_ADD(NOW(), INTERVAL #{ttlSeconds} SECOND), NOW())")
    int insertIfAbsent(@Param("key") String key,
                       @Param("record") IdempotencyRecord record,
                       @Param("ttlSeconds") long ttlSeconds);

    /** 原子复用过期行；刷新 TTL 后其他竞争者不能覆盖本次占位。 */
    @Update("UPDATE yc_webhook_idempotency "
            + "SET trace_id = #{record.traceId}, exec_id = #{record.execId}, status = #{record.status}, "
            + "success = #{record.success}, message = #{record.message}, duration_ms = #{record.durationMs}, "
            + "chain_name = #{record.chainName}, expires_at = DATE_ADD(NOW(), INTERVAL #{ttlSeconds} SECOND), "
            + "update_time = NOW() "
            + "WHERE idempotency_key = #{key} AND expires_at <= NOW()")
    int replaceExpired(@Param("key") String key,
                       @Param("record") IdempotencyRecord record,
                       @Param("ttlSeconds") long ttlSeconds);

    /** 仅同一 execId 的存活占坑可完成；返回 0 表示占坑已丢失或已终结。 */
    @Update("UPDATE yc_webhook_idempotency "
            + "SET trace_id = #{record.traceId}, exec_id = #{record.execId}, status = #{record.status}, "
            + "success = #{record.success}, message = #{record.message}, duration_ms = #{record.durationMs}, "
            + "chain_name = #{record.chainName}, expires_at = DATE_ADD(NOW(), INTERVAL #{ttlSeconds} SECOND), "
            + "update_time = NOW() "
            + "WHERE idempotency_key = #{key} AND exec_id = #{record.execId} "
            + "AND status IN ('ACCEPTED', 'PENDING') AND expires_at > NOW()")
    int complete(@Param("key") String key,
                 @Param("record") IdempotencyRecord record,
                 @Param("ttlSeconds") long ttlSeconds);

    @Delete("DELETE FROM yc_webhook_idempotency WHERE idempotency_key = #{key}")
    int deleteByKey(@Param("key") String key);

    int CLEANUP_BATCH_SIZE = 1000;

    @Delete("DELETE FROM yc_webhook_idempotency WHERE expires_at <= NOW() LIMIT " + CLEANUP_BATCH_SIZE)
    int deleteExpired();
}
