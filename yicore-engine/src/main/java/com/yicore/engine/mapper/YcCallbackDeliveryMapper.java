/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

public interface YcCallbackDeliveryMapper extends BaseMapper<YcCallbackDelivery> {

    @Insert("""
            INSERT INTO yc_callback_delivery (
                delivery_id, exec_id, trace_id, source, event_type,
                consumer_code, callback_path, delivery_key, payload_ciphertext,
                status, attempt_count, max_attempts, next_attempt_at,
                create_time, update_time
            ) VALUES (
                #{delivery.deliveryId}, #{delivery.execId}, #{delivery.traceId},
                #{delivery.source}, #{delivery.eventType}, #{delivery.consumerCode},
                #{delivery.callbackPath}, #{delivery.deliveryKey},
                #{delivery.payloadCiphertext}, #{delivery.status},
                #{delivery.attemptCount}, #{delivery.maxAttempts},
                #{delivery.nextAttemptAt}, #{delivery.createTime}, #{delivery.updateTime}
            )
            """)
    int insertPending(@Param("delivery") YcCallbackDelivery delivery);

    @Select("SELECT * FROM yc_callback_delivery WHERE delivery_id = #{deliveryId} LIMIT 1")
    YcCallbackDelivery selectByDeliveryId(@Param("deliveryId") Long deliveryId);

    @Select("""
            SELECT * FROM yc_callback_delivery
            WHERE exec_id = #{execId} AND event_type = #{eventType}
            LIMIT 1
            """)
    YcCallbackDelivery selectByExecution(@Param("execId") Long execId,
                                         @Param("eventType") String eventType);

    @Select("""
            SELECT * FROM yc_callback_delivery
            WHERE exec_id = #{execId} AND event_type = #{eventType}
            LIMIT 1 FOR UPDATE
            """)
    YcCallbackDelivery selectByExecutionCurrent(@Param("execId") Long execId,
                                                @Param("eventType") String eventType);

    @Select("SELECT * FROM yc_callback_delivery WHERE delivery_key = #{deliveryKey} LIMIT 1")
    YcCallbackDelivery selectByDeliveryKey(@Param("deliveryKey") String deliveryKey);

    @Select("""
            SELECT *
            FROM yc_callback_delivery
            WHERE status = 'PENDING'
              AND next_attempt_at <= #{now}
            ORDER BY next_attempt_at, delivery_id
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """)
    YcCallbackDelivery selectNextDueForUpdate(@Param("now") Instant now);

    @Update("""
            UPDATE yc_callback_delivery
            SET status = 'IN_FLIGHT',
                attempt_count = attempt_count + 1,
                lease_owner = #{owner},
                lease_until = #{leaseUntil},
                first_attempt_at = COALESCE(first_attempt_at, #{now}),
                completed_at = NULL,
                dead_lettered_at = NULL,
                update_time = #{now}
            WHERE delivery_id = #{deliveryId}
              AND status = 'PENDING'
              AND next_attempt_at <= #{now}
            """)
    int markClaimed(@Param("deliveryId") Long deliveryId,
                    @Param("owner") String owner,
                    @Param("leaseUntil") Instant leaseUntil,
                    @Param("now") Instant now);

    @Update("""
            UPDATE yc_callback_delivery
            SET lease_until = #{leaseUntil},
                update_time = #{now}
            WHERE delivery_id = #{deliveryId}
              AND status = 'IN_FLIGHT'
              AND lease_owner = #{owner}
            """)
    int renewOwnedLease(@Param("deliveryId") Long deliveryId,
                        @Param("owner") String owner,
                        @Param("leaseUntil") Instant leaseUntil,
                        @Param("now") Instant now);

    @Update("""
            UPDATE yc_callback_delivery
            SET status = 'PENDING',
                attempt_count = GREATEST(attempt_count - 1, 0),
                next_attempt_at = #{nextAttemptAt},
                lease_owner = NULL,
                lease_until = NULL,
                last_http_status = NULL,
                last_error_code = #{errorCode},
                last_error_message = #{errorMessage},
                update_time = #{now}
            WHERE delivery_id = #{deliveryId}
              AND status = 'IN_FLIGHT'
              AND lease_owner = #{owner}
            """)
    int requeueRejectedClaim(@Param("deliveryId") Long deliveryId,
                             @Param("owner") String owner,
                             @Param("nextAttemptAt") Instant nextAttemptAt,
                             @Param("errorCode") String errorCode,
                             @Param("errorMessage") String errorMessage,
                             @Param("now") Instant now);

    @Update("""
            UPDATE yc_callback_delivery
            SET status = 'PENDING',
                next_attempt_at = #{nextAttemptAt},
                lease_owner = NULL,
                lease_until = NULL,
                last_http_status = #{httpStatus},
                last_error_code = #{errorCode},
                last_error_message = #{errorMessage},
                update_time = #{now}
            WHERE delivery_id = #{deliveryId}
              AND status = 'IN_FLIGHT'
              AND lease_owner = #{owner}
            """)
    int requeueOwned(@Param("deliveryId") Long deliveryId,
                     @Param("owner") String owner,
                     @Param("nextAttemptAt") Instant nextAttemptAt,
                     @Param("httpStatus") Integer httpStatus,
                     @Param("errorCode") String errorCode,
                     @Param("errorMessage") String errorMessage,
                     @Param("now") Instant now);

    @Update("""
            UPDATE yc_callback_delivery
            SET status = #{status},
                lease_owner = NULL,
                lease_until = NULL,
                last_http_status = #{httpStatus},
                last_error_code = #{errorCode},
                last_error_message = #{errorMessage},
                dead_lettered_at = #{deadLetteredAt},
                completed_at = #{completedAt},
                update_time = #{completedAt}
            WHERE delivery_id = #{deliveryId}
              AND status = 'IN_FLIGHT'
              AND lease_owner = #{owner}
            """)
    int finishOwned(@Param("deliveryId") Long deliveryId,
                    @Param("owner") String owner,
                    @Param("status") String status,
                    @Param("httpStatus") Integer httpStatus,
                    @Param("errorCode") String errorCode,
                    @Param("errorMessage") String errorMessage,
                    @Param("deadLetteredAt") Instant deadLetteredAt,
                    @Param("completedAt") Instant completedAt);

    /** 租约过期且仍有重试次数时立即重新入队。 */
    @Update("""
            UPDATE yc_callback_delivery
            SET status = 'PENDING',
                next_attempt_at = #{now},
                lease_owner = NULL,
                lease_until = NULL,
                last_error_code = 'LEASE_EXPIRED',
                last_error_message = #{errorMessage},
                update_time = #{now}
            WHERE status = 'IN_FLIGHT'
              AND lease_until < #{now}
              AND attempt_count < max_attempts
            """)
    int recoverExpired(@Param("now") Instant now,
                       @Param("errorMessage") String errorMessage);

    /** 租约过期且重试次数耗尽时进入死信。 */
    @Update("""
            UPDATE yc_callback_delivery
            SET status = 'DEAD_LETTER',
                lease_owner = NULL,
                lease_until = NULL,
                last_error_code = 'LEASE_EXPIRED',
                last_error_message = #{errorMessage},
                dead_lettered_at = #{now},
                completed_at = #{now},
                update_time = #{now}
            WHERE status = 'IN_FLIGHT'
              AND lease_until < #{now}
              AND attempt_count >= max_attempts
            """)
    int deadLetterExpiredLeases(@Param("now") Instant now,
                                @Param("errorMessage") String errorMessage);

    @Update("""
            UPDATE yc_callback_delivery
            SET status = 'PENDING',
                attempt_count = 0,
                max_attempts = #{maxAttempts},
                next_attempt_at = #{now},
                lease_owner = NULL,
                lease_until = NULL,
                last_http_status = NULL,
                last_error_code = NULL,
                last_error_message = NULL,
                first_attempt_at = NULL,
                completed_at = NULL,
                dead_lettered_at = NULL,
                update_time = #{now}
            WHERE delivery_id = #{deliveryId}
              AND status = 'DEAD_LETTER'
            """)
    int redriveDeadLetter(@Param("deliveryId") Long deliveryId,
                          @Param("maxAttempts") int maxAttempts,
                          @Param("now") Instant now);

    @Select("""
            SELECT COUNT(*) FROM yc_callback_delivery
            WHERE status = 'PENDING' AND next_attempt_at <= #{now}
            """)
    long countDue(@Param("now") Instant now);

    @Select("""
            SELECT COUNT(*) FROM yc_callback_delivery
            WHERE status = 'IN_FLIGHT' AND lease_until < #{now}
            """)
    long countExpiredLeases(@Param("now") Instant now);

    @Select("SELECT COUNT(*) FROM yc_callback_delivery WHERE status = 'DEAD_LETTER'")
    long countDeadLetters();
}
