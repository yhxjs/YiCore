/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryLeaseService;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryLogMirror;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryPayloadCodec;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryService;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.service.YcExecuteService;
import com.yicore.runtime.budget.CancellationSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Verifies claim fencing with the production schema, services, transactions and mapper SQL. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class ClaimLeaseMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final String SCHEMA = "yc_claim_lease_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final Instant NOW = Instant.parse("2026-10-05T02:00:00Z");
    private static final Instant RECLAIM_AT = NOW.plusSeconds(61);
    private static final String INSTANCE = "same-instance";
    private static AnnotationConfigApplicationContext context;
    private static boolean created;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + SCHEMA);
            created = true;
            statement.execute("USE " + SCHEMA);
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            statement.execute(Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));


        }
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
    }

    @AfterAll
    static void cleanUpDatabase() throws Exception {
        if (context != null) context.close();
        if (created) {
            try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
                 Statement statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + SCHEMA);
            }
        }
    }

    @BeforeEach
    void seedQueues() {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.update("DELETE FROM yc_callback_delivery");
        jdbc.update("DELETE FROM yc_execution_job");
        jdbc.update("DELETE FROM yc_exec_log");
        jdbc.update("""
                INSERT INTO yc_execution_job (exec_id, trace_id, consumer_code, chain_name,
                    payload_ciphertext, status, attempt_count, max_attempts, next_attempt_at)
                VALUES (42, 'trace-42', 'consumer', 'orders', 'payload', 'QUEUED', 0, 3, ?)
                """, java.sql.Timestamp.from(NOW));
        jdbc.update("""
                INSERT INTO yc_callback_delivery (delivery_id, exec_id, trace_id, source,
                    event_type, consumer_code, callback_path, delivery_key, payload_ciphertext,
                    status, attempt_count, max_attempts, next_attempt_at)
                VALUES (100, 42, 'trace-42', 'ASYNC', 'CHAIN_FINISHED', 'consumer', '/callback',
                    ?, 'payload', 'PENDING', 0, 3, ?)
                """, "d".repeat(64), java.sql.Timestamp.from(NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "rejected", "dead-letter"})
    void oldExecutionClaimCannotMutateReclaimedJob(String transition) {
        AsyncExecutionLeaseService leases = context.getBean(AsyncExecutionLeaseService.class);
        YcExecutionJob first = leases.claimNext(INSTANCE, NOW, NOW.plusSeconds(60));
        assertNotNull(first);
        switch (transition) {
            case "expired" -> assertEquals(1, leases.recoverExpired(RECLAIM_AT).total());
            case "rejected" -> assertTrue(leases.requeueRejectedClaim(42L, first.getLeaseOwner(),
                    RECLAIM_AT, ExecutionJobFailureStage.WORKER, "REJECTED", "local executor rejected"));
            case "dead-letter" -> {
                assertTrue(leases.finishOwned(42L, first.getLeaseOwner(), ExecutionJobStatus.FAILED,
                        ExecutionJobFailureStage.WORKER, "PERMANENT", "dead letter", NOW, NOW));
                assertEquals(1, context.getBean(YcExecutionJobMapper.class)
                        .requeueDeadLetter(42L, 3, RECLAIM_AT));
            }
            default -> throw new AssertionError(transition);
        }
        YcExecutionJob reclaimed = leases.claimNext(INSTANCE, RECLAIM_AT, RECLAIM_AT.plusSeconds(60));
        assertNotNull(reclaimed);
        String stale = first.getLeaseOwner();
        assertAll(
                () -> assertFalse(rolledBack(() -> leases.checkpointResult(42L, stale, "stale", RECLAIM_AT))),
                () -> assertFalse(rolledBack(() -> leases.renewOwnedLease(42L, stale,
                        RECLAIM_AT.plusSeconds(120), RECLAIM_AT))),
                () -> assertFalse(rolledBack(() -> leases.requeueOwned(42L, stale, RECLAIM_AT,
                        ExecutionJobFailureStage.WORKER, "STALE", "stale"))),
                () -> assertFalse(rolledBack(() -> leases.requeueRejectedClaim(42L, stale, RECLAIM_AT,
                        ExecutionJobFailureStage.WORKER, "STALE", "stale"))),
                () -> assertFalse(rolledBack(() -> leases.finishOwned(42L, stale, ExecutionJobStatus.SUCCEEDED,
                        null, null, null, null, RECLAIM_AT))),
                () -> assertNotEquals(stale, reclaimed.getLeaseOwner()));
        if (!"expired".equals(transition)) assertEquals(first.getAttemptCount(), reclaimed.getAttemptCount());
        assertTrue(leases.checkpointResult(42L, reclaimed.getLeaseOwner(), "current", RECLAIM_AT));
        assertTrue(leases.renewOwnedLease(42L, reclaimed.getLeaseOwner(), RECLAIM_AT.plusSeconds(120), RECLAIM_AT));
        assertTrue(leases.finishOwned(42L, reclaimed.getLeaseOwner(), ExecutionJobStatus.SUCCEEDED,
                null, null, null, null, RECLAIM_AT));
        assertEquals("current", context.getBean(YcExecutionJobMapper.class).selectByExecId(42L).getResultCiphertext());
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "rejected", "dead-letter"})
    void oldCallbackClaimCannotMutateReclaimedDelivery(String transition) {
        CallbackDeliveryLeaseService leases = context.getBean(CallbackDeliveryLeaseService.class);
        YcCallbackDelivery first = leases.claimNext(INSTANCE, NOW, NOW.plusSeconds(60));
        assertNotNull(first);
        switch (transition) {
            case "expired" -> assertEquals(1, leases.recoverExpired(RECLAIM_AT));
            case "rejected" -> assertTrue(leases.requeueRejectedClaim(100L, first.getLeaseOwner(),
                    RECLAIM_AT, "REJECTED", "local executor rejected", RECLAIM_AT));
            case "dead-letter" -> {
                assertTrue(leases.finishDeadLetter(100L, first.getLeaseOwner(), 400, "PERMANENT", "dead letter", NOW));
                assertEquals(1, context.getBean(YcCallbackDeliveryMapper.class)
                        .redriveDeadLetter(100L, 3, RECLAIM_AT));
            }
            default -> throw new AssertionError(transition);
        }
        YcCallbackDelivery reclaimed = leases.claimNext(INSTANCE, RECLAIM_AT, RECLAIM_AT.plusSeconds(60));
        assertNotNull(reclaimed);
        String stale = first.getLeaseOwner();
        assertAll(
                () -> assertFalse(rolledBack(() -> leases.renewOwnedLease(100L, stale,
                        RECLAIM_AT.plusSeconds(120), RECLAIM_AT))),
                () -> assertFalse(rolledBack(() -> leases.requeueOwned(100L, stale, RECLAIM_AT,
                        503, "STALE", "stale", RECLAIM_AT))),
                () -> assertFalse(rolledBack(() -> leases.requeueRejectedClaim(100L, stale, RECLAIM_AT,
                        "STALE", "stale", RECLAIM_AT))),
                () -> assertFalse(rolledBack(() -> leases.finishDelivered(100L, stale, 204, RECLAIM_AT))),
                () -> assertFalse(rolledBack(() -> leases.finishDeadLetter(100L, stale, 400,
                        "STALE", "stale", RECLAIM_AT))),
                () -> assertNotEquals(stale, reclaimed.getLeaseOwner()));
        if (!"expired".equals(transition)) assertEquals(first.getAttemptCount(), reclaimed.getAttemptCount());
        assertTrue(leases.renewOwnedLease(100L, reclaimed.getLeaseOwner(), RECLAIM_AT.plusSeconds(120), RECLAIM_AT));
        assertTrue(leases.finishDelivered(100L, reclaimed.getLeaseOwner(), 204, RECLAIM_AT));
        assertEquals("DELIVERED", context.getBean(YcCallbackDeliveryMapper.class)
                .selectByDeliveryId(100L).getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-started", "started", "checkpointed", "callback-enqueued"})
    void exhaustedLeaseRecoveryPreservesExecutionEvidence(String crashPoint) {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.update("UPDATE yc_execution_job SET attempt_count = 2");
        AsyncExecutionLeaseService leases = context.getBean(AsyncExecutionLeaseService.class);
        YcExecutionJob claimed = leases.claimNext(INSTANCE, NOW, NOW.plusSeconds(60));
        assertNotNull(claimed);
        if (!"not-started".equals(crashPoint)) {
            jdbc.update("""
                    INSERT INTO yc_exec_log (id, trace_id, chain_name, trace_status)
                    VALUES (42, 'trace-42', 'orders', 'RUNNING')
                    """);
        }
        boolean checkpointed = "checkpointed".equals(crashPoint) || "callback-enqueued".equals(crashPoint);
        if (checkpointed) {
            assertTrue(leases.checkpointResult(42L, claimed.getLeaseOwner(), "complete-result", NOW));
        }
        if (!"callback-enqueued".equals(crashPoint)) {
            jdbc.update("DELETE FROM yc_callback_delivery");
        }

        AsyncExecutionLeaseService.RecoverySummary summary = leases.recoverExpired(RECLAIM_AT);
        assertEquals(1, summary.total());
        assertEquals(checkpointed ? 1 : 0, summary.checkpointed());
        assertEquals("started".equals(crashPoint) ? 1 : 0, summary.indeterminate());
        assertEquals("not-started".equals(crashPoint) ? 1 : 0, summary.failed());

        YcExecutionJob recovered = context.getBean(YcExecutionJobMapper.class).selectByExecId(42L);
        assertEquals(checkpointed ? "QUEUED" : "started".equals(crashPoint) ? "INDETERMINATE" : "FAILED",
                recovered.getStatus());
        assertEquals(checkpointed ? "complete-result" : null, recovered.getResultCiphertext());
        if ("started".equals(crashPoint)) {
            assertEquals("UNKNOWN", jdbc.queryForObject(
                    "SELECT trace_status FROM yc_exec_log WHERE id=42", String.class));
        }
        assertEquals("callback-enqueued".equals(crashPoint) ? 1 : 0,
                jdbc.queryForObject("SELECT COUNT(*) FROM yc_callback_delivery", Integer.class));
        assertFalse(leases.checkpointResult(42L, claimed.getLeaseOwner(), "stale", RECLAIM_AT));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void finalAttemptCheckpointRestoresOneOutboxRecordAndSuccessfulJob(boolean callbackAlreadyEnqueued) {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.update("DELETE FROM yc_callback_delivery");
        AsyncExecutionPayloadCodec codec = new AsyncExecutionPayloadCodec(
                new ObjectMapper().findAndRegisterModules(), testCipher());
        AsyncExecutionEnvelope envelope = new AsyncExecutionEnvelope("orders", Map.of(), null, null,
                "/callback", "consumer", InteractionCryptoSuite.RSA_AES, "fingerprint", NOW, null, null, 1L);
        jdbc.update("UPDATE yc_execution_job SET attempt_count=2, payload_ciphertext=?",
                codec.encryptEnvelope(envelope));
        AsyncExecutionLeaseService leases = context.getBean(AsyncExecutionLeaseService.class);
        YcExecutionJob claimed = leases.claimNext(INSTANCE, NOW, NOW.plusSeconds(60));
        assertNotNull(claimed);
        YcDebugResultVO result = new YcDebugResultVO();
        result.setTraceId("trace-42");
        result.setChainCode("orders");
        result.setSuccess(true);
        result.setExecutionStatus("SUCCEEDED");
        result.setData(Map.of("completed", true));
        assertTrue(leases.checkpointResult(42L, claimed.getLeaseOwner(), codec.encryptResult(result), NOW));
        EncryptedWebhookCallbackDispatcher callbacks = context.getBean(EncryptedWebhookCallbackDispatcher.class);
        if (callbackAlreadyEnqueued) {
            CallbackPayload payload = new CallbackPayload();
            payload.setExecId(42L);
            payload.setTraceId("trace-42");
            payload.setChainName("orders");
            payload.setSuccess(true);
            callbacks.dispatch(CallbackDeliverySource.ASYNC,
                    new WebhookRequestContext("consumer", InteractionCryptoSuite.RSA_AES, "fingerprint", NOW, 1L),
                    "/callback", payload, 42L);
        }

        assertEquals(1, leases.recoverExpired(RECLAIM_AT).checkpointed());
        YcExecutionJob reclaimed = leases.claimNext(INSTANCE, RECLAIM_AT, RECLAIM_AT.plusSeconds(60));
        assertNotNull(reclaimed);
        YcExecuteService execute = mock(YcExecuteService.class);
        AsyncExecutionJobProcessor processor = new AsyncExecutionJobProcessor(leases,
                mock(AsyncExecutionRecoveryService.class), codec, execute, callbacks,
                new ExecutionProperties(), Clock.fixed(RECLAIM_AT, ZoneOffset.UTC),
                (id, owner) -> { throw new AssertionError("unexpected lease loss"); });
        processor.process(reclaimed, new CancellationSource());

        verifyNoInteractions(execute);
        assertEquals("SUCCEEDED", context.getBean(YcExecutionJobMapper.class).selectByExecId(42L).getStatus());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_callback_delivery", Integer.class));
    }

    @Test
    void recoveryReadsExecutionLogsCommittedAfterTheTransactionSnapshot() {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.update("""
                UPDATE yc_execution_job SET status='RUNNING', attempt_count=3,
                    lease_owner='expired-42', lease_until=?
                """, java.sql.Timestamp.from(NOW));
        jdbc.update("""
                INSERT INTO yc_execution_job (exec_id, trace_id, consumer_code, chain_name,
                    payload_ciphertext, status, attempt_count, max_attempts, next_attempt_at,
                    lease_owner, lease_until)
                VALUES (43, 'trace-43', 'consumer', 'orders', 'payload', 'RUNNING', 3, 3, ?, 'expired-43', ?)
                """, java.sql.Timestamp.from(NOW), java.sql.Timestamp.from(NOW));
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        transactions.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        try (var writer = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                // A consistent read fixes an empty snapshot before the old worker commits its start record.
                assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_exec_log", Integer.class));
                assertEquals(1, assertDoesNotThrow(() -> writer.submit(() -> jdbc.update("""
                        INSERT INTO yc_exec_log (id, trace_id, chain_name, trace_status)
                        VALUES (43, 'trace-43', 'orders', 'RUNNING')
                        """)).get(10, TimeUnit.SECONDS)));

                AsyncExecutionLeaseService.RecoverySummary result = context.getBean(AsyncExecutionLeaseService.class)
                        .recoverExpired(RECLAIM_AT);

                assertEquals(1, result.indeterminate());
                assertEquals(1, result.failed());
            });
        }
        assertEquals("INDETERMINATE", context.getBean(YcExecutionJobMapper.class).selectByExecId(43L).getStatus());
        assertEquals("UNKNOWN", jdbc.queryForObject("SELECT trace_status FROM yc_exec_log WHERE id=43", String.class));
    }

    private static InteractionMasterKeyCipher testCipher() {
        return new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(new byte[32]));
    }

    private boolean rolledBack(BooleanSupplier operation) {
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        return Boolean.TRUE.equals(transactions.execute(status -> {
            status.setRollbackOnly();
            return operation.getAsBoolean();
        }));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TestConfiguration {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD);
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            var configuration = new org.apache.ibatis.session.Configuration();
            configuration.setMapUnderscoreToCamelCase(true);
            SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }

        @Bean
        YcExecutionJobMapper executionMapper(SqlSessionFactory factory) throws Exception {
            return mapper(YcExecutionJobMapper.class, factory);
        }

        @Bean
        YcCallbackDeliveryMapper callbackMapper(SqlSessionFactory factory) throws Exception {
            return mapper(YcCallbackDeliveryMapper.class, factory);
        }

        @Bean
        AsyncExecutionLeaseService executionLeases(YcExecutionJobMapper mapper, SqlSessionFactory factory)
                throws Exception {
            return new AsyncExecutionLeaseService(mapper,
                    new AsyncExecutionRecoveryService(mapper(YcExecLogMapper.class, factory)));
        }

        @Bean
        CallbackDeliveryLeaseService callbackLeases(YcCallbackDeliveryMapper mapper) {
            return new CallbackDeliveryLeaseService(mapper);
        }

        @Bean
        CallbackDeliveryService callbackService(YcCallbackDeliveryMapper mapper) {
            return new CallbackDeliveryService(mapper,
                    new CallbackDeliveryPayloadCodec(new ObjectMapper().findAndRegisterModules(), testCipher()),
                    mock(CallbackDeliveryLogMirror.class), new ExecutionProperties());
        }

        private <T> T mapper(Class<T> type, SqlSessionFactory factory) throws Exception {
            MapperFactoryBean<T> mapper = new MapperFactoryBean<>(type);
            mapper.setSqlSessionFactory(factory);
            mapper.afterPropertiesSet();
            return mapper.getObject();
        }
    }
}
