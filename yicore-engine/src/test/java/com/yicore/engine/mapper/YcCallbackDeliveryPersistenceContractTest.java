/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YcCallbackDeliveryPersistenceContractTest {

    @Test
    void duplicateKeyRecoveryUsesACurrentRead() throws Exception {
        Method select = YcCallbackDeliveryMapper.class.getMethod(
                "selectByExecutionCurrent", Long.class, String.class);
        String currentReadSql = sql(select.getAnnotation(Select.class).value());
        assertTrue(currentReadSql.contains("exec_id = #{execId} AND event_type = #{eventType}"));
        assertTrue(currentReadSql.contains("LIMIT 1 FOR UPDATE"));
    }

    @Test
    void versionOneDefinesDurableDeliveryStateAndIndexes() throws Exception {
        String sql = Files.readString(repositoryRoot().resolve(
                "yicore-server/src/main/resources/db/migration/"
                        + "V1__current_schema.sql"));

        assertTrue(sql.contains("CREATE TABLE `yc_callback_delivery`"));
        assertTrue(sql.contains("uk_yc_callback_delivery_exec_event"));
        assertTrue(sql.contains("uk_yc_callback_delivery_key"));
        assertTrue(sql.contains("idx_yc_callback_delivery_due"));
        assertTrue(sql.contains("idx_yc_callback_delivery_dead"));
        assertTrue(sql.contains("'PENDING', 'IN_FLIGHT', 'DELIVERED', 'DEAD_LETTER'"));
        assertTrue(sql.contains("'SYNC', 'ASYNC'"));
        assertTrue(sql.contains("`attempt_count` >= 0 AND `max_attempts` > 0"));
    }

    @Test
    void entityAndMapperEnforceLeaseOwnership() throws Exception {
        TableName table = YcCallbackDelivery.class.getAnnotation(TableName.class);
        assertNotNull(table);
        assertEquals("yc_callback_delivery", table.value());
        Field id = YcCallbackDelivery.class.getDeclaredField("deliveryId");
        assertNotNull(id.getAnnotation(TableId.class));

        Method select = YcCallbackDeliveryMapper.class.getMethod(
                "selectNextDueForUpdate", Instant.class);
        String claimSql = sql(select.getAnnotation(Select.class).value());
        assertTrue(claimSql.contains("FOR UPDATE SKIP LOCKED"));
        assertTrue(claimSql.contains("status = 'PENDING'"));

        assertOwnedUpdate("renewOwnedLease", Long.class, String.class,
                Instant.class, Instant.class);
        Method rejected = assertOwnedUpdate("requeueRejectedClaim",
                Long.class, String.class, Instant.class,
                String.class, String.class, Instant.class);
        assertTrue(sql(rejected.getAnnotation(Update.class).value()).contains(
                "attempt_count = GREATEST(attempt_count - 1, 0)"));
        assertOwnedUpdate("requeueOwned", Long.class, String.class,
                Instant.class, Integer.class, String.class, String.class, Instant.class);
        assertOwnedUpdate("finishOwned", Long.class, String.class,
                String.class, Integer.class, String.class, String.class,
                Instant.class, Instant.class);

        Method redrive = YcCallbackDeliveryMapper.class.getMethod(
                "redriveDeadLetter", Long.class, int.class, Instant.class);
        String redriveSql = sql(redrive.getAnnotation(Update.class).value());
        assertTrue(redriveSql.contains("status = 'DEAD_LETTER'"));
        assertTrue(redriveSql.contains("attempt_count = 0"));
    }

    @Test
    void expiredLeaseRecoveryCapsRetriesAtRowMaxAttempts() throws Exception {
        Method recover = YcCallbackDeliveryMapper.class.getMethod(
                "recoverExpired", Instant.class, String.class);
        String recoverSql = sql(recover.getAnnotation(Update.class).value());

        assertTrue(recoverSql.contains("status = 'PENDING'"));
        assertTrue(recoverSql.contains("lease_until < #{now}"));
        assertTrue(recoverSql.contains("attempt_count < max_attempts"),
                "expired-lease recovery must not re-queue rows at the cap");
    }

    @Test
    void expiredLeaseRecoveryDeadLettersExhaustedRowsInsteadOfRequeue()
            throws Exception {
        Method deadLetter = YcCallbackDeliveryMapper.class.getMethod(
                "deadLetterExpiredLeases", Instant.class, String.class);
        String deadLetterSql = sql(
                deadLetter.getAnnotation(Update.class).value());

        assertTrue(deadLetterSql.contains("status = 'DEAD_LETTER'"));
        assertTrue(deadLetterSql.contains("lease_until < #{now}"));
        assertTrue(deadLetterSql.contains("attempt_count >= max_attempts"),
                "dead-letter must target exactly the rows recoverExpired skips");
        assertTrue(deadLetterSql.contains("last_error_code = 'LEASE_EXPIRED'"));
        assertTrue(deadLetterSql.contains("dead_lettered_at = #{now}"));
        assertTrue(deadLetterSql.contains("completed_at = #{now}"));
    }

    private static Method assertOwnedUpdate(String name, Class<?>... parameterTypes)
            throws Exception {
        Method method = YcCallbackDeliveryMapper.class.getMethod(name, parameterTypes);
        String updateSql = sql(method.getAnnotation(Update.class).value());
        assertTrue(updateSql.contains("status = 'IN_FLIGHT'"), name);
        assertTrue(updateSql.contains("lease_owner = #{owner}"), name);
        return method;
    }

    private static String sql(String[] fragments) {
        return String.join(" ", fragments).replaceAll("\\s+", " ").trim();
    }

    private static Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        return "yicore-engine".equals(current.getFileName().toString())
                ? current.getParent() : current;
    }
}
