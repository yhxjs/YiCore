/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.annotation.TableName;
import com.yicore.engine.domain.po.YcExecutionJob;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YcExecutionJobPersistenceContractTest {

    @Test
    void versionOneDefinesDurableStateLeaseAndDeadLetterColumns() throws Exception {
        String sql = Files.readString(repositoryRoot().resolve(
                "yicore-server/src/main/resources/db/migration/"
                        + "V1__current_schema.sql"));

        assertTrue(sql.contains("CREATE TABLE `yc_execution_job`"));
        assertTrue(sql.contains("`status`"));
        assertTrue(sql.contains("`payload_ciphertext`"));
        assertTrue(sql.contains("`result_ciphertext`"));
        assertTrue(sql.contains("`lease_owner`"));
        assertTrue(sql.contains("`lease_until`"));
        assertTrue(sql.contains("`dead_lettered_at`"));
        assertTrue(sql.contains("idx_yc_execution_job_due"));
        assertTrue(sql.contains("chk_yc_execution_job_status"));
        assertTrue(sql.contains("INDETERMINATE"));
    }

    @Test
    void entityAndMapperEnforceLeaseOwnership() throws Exception {
        TableName table = YcExecutionJob.class.getAnnotation(TableName.class);
        assertNotNull(table);
        assertEquals("yc_execution_job", table.value());

        Method select = YcExecutionJobMapper.class.getMethod(
                "selectNextDueForUpdate", Instant.class);
        String selectSql = sql(select.getAnnotation(Select.class).value());
        assertTrue(selectSql.contains("FOR UPDATE SKIP LOCKED"));
        assertTrue(selectSql.contains("status = 'QUEUED'"));

        assertOwnedUpdate("checkpointResult", Long.class, String.class,
                String.class, Instant.class);
        assertOwnedUpdate("renewOwnedLease", Long.class, String.class,
                Instant.class, Instant.class);
        Method rejected = assertOwnedUpdate("requeueRejectedClaim",
                Long.class, String.class, Instant.class,
                String.class, String.class, String.class);
        String rejectedSql = sql(rejected.getAnnotation(Update.class).value());
        assertTrue(rejectedSql.contains(
                "attempt_count = GREATEST(attempt_count - 1, 0)"));
        assertOwnedUpdate("requeueOwned", Long.class, String.class,
                Instant.class, String.class, String.class, String.class);
        assertOwnedUpdate("finishOwned", Long.class, String.class,
                String.class, String.class, String.class, String.class,
                Instant.class, Instant.class);
    }

    @Test
    void executionLogLookupGuardsBothStableIdentities() throws Exception {
        Method method = YcExecLogMapper.class.getMethod(
                "selectByExecutionIdentity", Long.class, String.class);
        String selectSql = sql(method.getAnnotation(Select.class).value());

        assertTrue(selectSql.contains("id = #{execId}"));
        assertTrue(selectSql.contains("trace_id = #{traceId}"));
        assertTrue(selectSql.contains("FOR UPDATE"));
    }

    @Test
    void expiredLeaseRecoveryCapsRetriesAtRowMaxAttempts() throws Exception {
        Method recover = YcExecutionJobMapper.class.getMethod(
                "recoverExpired", Instant.class, String.class);
        String recoverSql = sql(recover.getAnnotation(Update.class).value());

        assertTrue(recoverSql.contains("status = 'QUEUED'"));
        assertTrue(recoverSql.contains("lease_until < #{now}"));
        assertTrue(recoverSql.contains("attempt_count < max_attempts"),
                "bulk recovery must leave exhausted rows for result-aware recovery");
    }

    @Test
    void exhaustedLeaseRecoveryLocksABoundedBatchForResultInspection()
            throws Exception {
        Method select = YcExecutionJobMapper.class.getMethod(
                "selectExhaustedExpiredForUpdate", Instant.class);
        String selectSql = sql(select.getAnnotation(Select.class).value());

        assertTrue(selectSql.contains("status = 'RUNNING'"));
        assertTrue(selectSql.contains("lease_until < #{now}"));
        assertTrue(selectSql.contains("attempt_count >= max_attempts"));
        assertTrue(selectSql.contains("LIMIT 100"));
        assertTrue(selectSql.contains("FOR UPDATE SKIP LOCKED"));
    }

    private static Method assertOwnedUpdate(String name, Class<?>... parameterTypes)
            throws Exception {
        Method method = YcExecutionJobMapper.class.getMethod(name, parameterTypes);
        String updateSql = sql(method.getAnnotation(Update.class).value());
        assertTrue(updateSql.contains("status = 'RUNNING'"), name);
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
