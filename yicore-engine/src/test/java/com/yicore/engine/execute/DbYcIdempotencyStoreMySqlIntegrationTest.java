/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.mapper.YcWebhookIdempotencyMapper;
import com.yicore.engine.interaction.mapper.YcInteractionNonceMapper;
import com.yicore.engine.interaction.web.InteractionWebhookService;
import com.yicore.engine.interaction.config.InteractionProperties;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Verifies the production mapper against the Redis-disabled MySQL schema. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class DbYcIdempotencyStoreMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final String SCHEMA = "yc_db_idempotency_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String KEY = "a".repeat(64);
    private static final Duration TTL = Duration.ofMinutes(1);
    private static JdbcTemplate jdbc;
    private static DbYcIdempotencyStore store;
    private static YcWebhookIdempotencyMapper idempotencyMapper;
    private static YcInteractionNonceMapper nonceMapper;
    private static boolean created;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("SELECT VERSION()")) {
                assertTrue(result.next());
                assertTrue(result.getString(1).startsWith("8."));
            }
            statement.execute("CREATE DATABASE " + SCHEMA);
            created = true;
            statement.execute("USE " + SCHEMA);
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();

            String schema = Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql"));
            for (String table : List.of("yc_webhook_idempotency", "yc_interaction_nonce")) {
                int start = schema.indexOf("CREATE TABLE `" + table + "`");
                statement.execute(schema.substring(start, schema.indexOf(';', start) + 1));
            }
        }
        var dataSource = new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD);
        jdbc = new JdbcTemplate(dataSource);
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(YcWebhookIdempotencyMapper.class);
        configuration.addMapper(YcInteractionNonceMapper.class);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        SqlSessionFactory sessions = factory.getObject();
        assertNotNull(sessions);
        var template = new SqlSessionTemplate(sessions);
        idempotencyMapper = template.getMapper(YcWebhookIdempotencyMapper.class);
        nonceMapper = template.getMapper(YcInteractionNonceMapper.class);
        store = new DbYcIdempotencyStore(idempotencyMapper);
    }

    @AfterAll
    static void cleanUpDatabase() throws Exception {
        if (created) {
            try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
                 var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + SCHEMA);
            }
        }
    }

    @BeforeEach
    void resetRows() {
        jdbc.update("DELETE FROM yc_webhook_idempotency");
        jdbc.update("DELETE FROM yc_interaction_nonce");
    }

    @Test
    void firstReservationStoresCorrectColumnsAndLiveDuplicateCannotReplaceIt() {
        IdempotencyRecord pending = record(1L, "PENDING");
        assertTrue(store.tryBegin(KEY, pending, TTL));
        assertEquals(pending, store.get(KEY));
        assertFalse(store.tryBegin(KEY, record(2L, "PENDING"), TTL));
        assertEquals(pending, store.get(KEY));
    }

    @Test
    void completionReplaysAllFieldsButCannotInsertAnUnownedStorageKey() {
        assertTrue(store.tryBegin(KEY, record(1L, "PENDING"), TTL));
        IdempotencyRecord terminal = record(1L, "SUCCEEDED");
        store.complete(KEY, terminal, TTL);
        assertEquals(terminal, store.get(KEY));
        String otherKey = "b".repeat(64);
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(otherKey, record(2L, "SUCCEEDED"), TTL));
        assertNull(store.get(otherKey));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_webhook_idempotency", Integer.class));
    }

    @Test
    void staleCompletionCannotOverwriteReusedReservationOrTerminalState() {
        assertTrue(store.tryBegin(KEY, record(1L, "PENDING"), TTL));
        jdbc.update("UPDATE yc_webhook_idempotency SET expires_at = NOW() - INTERVAL 1 SECOND");
        assertTrue(store.tryBegin(KEY, record(2L, "PENDING"), TTL));
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(KEY, record(1L, "SUCCEEDED"), TTL));
        assertEquals(record(2L, "PENDING"), store.get(KEY));
        store.complete(KEY, record(2L, "SUCCEEDED"), TTL);
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(KEY, record(2L, "FAILED"), TTL));
        assertEquals(record(2L, "SUCCEEDED"), store.get(KEY));
    }

    @Test
    void expiredCompletionCannotReviveTheRecord() {
        assertTrue(store.tryBegin(KEY, record(1L, "PENDING"), TTL));
        jdbc.update("UPDATE yc_webhook_idempotency SET expires_at = NOW() - INTERVAL 1 SECOND");
        assertThrows(YcIdempotencyStoreException.class,
                () -> store.complete(KEY, record(1L, "SUCCEEDED"), TTL));
        assertNull(store.get(KEY));
    }

    @Test
    void expiredReservationCanBeReusedImmediatelyWithoutCleanup() {
        insertExpired();
        assertNull(store.get(KEY));
        IdempotencyRecord next = record(2L, "PENDING");
        assertTrue(store.tryBegin(KEY, next, TTL));
        assertEquals(next, store.get(KEY));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_webhook_idempotency", Integer.class));
    }

    @Test
    void concurrentFreshReservationsHaveExactlyOneWinner() throws Exception {
        assertSingleWinner();
    }

    @Test
    void concurrentExpiredKeyReuseHasExactlyOneWinner() throws Exception {
        insertExpired();
        assertSingleWinner();
    }

    @Test
    void cleanupDeletesOnlyExpiredRowsAndRemoveAllowsFreshReservation() {
        insertExpired();
        String liveKey = "c".repeat(64);
        assertTrue(store.tryBegin(liveKey, record(3L, "PENDING"), TTL));
        assertEquals(1, store.cleanupExpired());
        assertNull(store.get(KEY));
        assertNotNull(store.get(liveKey));
        store.remove(liveKey);
        assertTrue(store.tryBegin(liveKey, record(4L, "PENDING"), TTL));
    }

    @Test
    void idempotencyCleanupBoundsStatementsAndRoundsAndConvergesWithoutDeletingLiveRows() {
        jdbc.update("INSERT INTO yc_webhook_idempotency (idempotency_key, expires_at) "
                + "SELECT LPAD(n, 64, '0'), NOW() - INTERVAL 1 SECOND FROM " + numbers(101_037));
        String liveKey = "f".repeat(64);
        assertTrue(store.tryBegin(liveKey, record(3L, "PENDING"), Duration.ofHours(1)));
        assertEquals(1000, idempotencyMapper.deleteExpired());
        assertEquals(100_000, store.cleanupExpired());
        assertEquals(38, jdbc.queryForObject("SELECT COUNT(*) FROM yc_webhook_idempotency", Integer.class));
        assertEquals(37, store.cleanupExpired());
        assertEquals(0, store.cleanupExpired());
        assertNotNull(store.get(liveKey));
    }

    @Test
    void nonceCleanupBoundsStatementsAndRoundsAndConvergesWithoutDeletingLiveRows() {
        jdbc.update("INSERT INTO yc_interaction_nonce (consumer_code, nonce_hash, expires_at) "
                + "SELECT 'cleanup-test', LPAD(n, 64, '0'), NOW() - INTERVAL 1 SECOND FROM " + numbers(101_037));
        nonceMapper.insertNonce("cleanup-test", "f".repeat(64), Duration.ofHours(1).toNanos() / 1000);
        var service = new InteractionWebhookService(null, null, nonceMapper, null, new InteractionProperties());
        assertEquals(1000, nonceMapper.deleteExpired());
        assertEquals(100_000, service.cleanupExpiredNonces());
        assertEquals(38, jdbc.queryForObject("SELECT COUNT(*) FROM yc_interaction_nonce", Integer.class));
        assertEquals(37, service.cleanupExpiredNonces());
        assertEquals(0, service.cleanupExpiredNonces());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_interaction_nonce WHERE nonce_hash = ?",
                Integer.class, "f".repeat(64)));
    }

    private static String numbers(int count) {
        String digits = "(SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 "
                + "UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 "
                + "UNION ALL SELECT 8 UNION ALL SELECT 9)";
        String value = "a.n + 10*b.n + 100*c.n + 1000*d.n + 10000*e.n + 100000*f.n";
        return "(SELECT " + value + " n FROM " + digits + " a CROSS JOIN " + digits + " b CROSS JOIN "
                + digits + " c CROSS JOIN " + digits + " d CROSS JOIN " + digits + " e CROSS JOIN "
                + digits + " f WHERE " + value + " < " + count + ") numbers";
    }

    private void insertExpired() {
        jdbc.update("INSERT INTO yc_webhook_idempotency(idempotency_key, trace_id, exec_id, status, expires_at) "
                        + "VALUES (?, 'old', 1, 'SUCCEEDED', NOW() - INTERVAL 1 SECOND)", KEY);
    }

    private void assertSingleWinner() throws Exception {
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                started.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return store.tryBegin(KEY, record(1L, "PENDING"), TTL);
            });
            var second = executor.submit(() -> {
                started.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return store.tryBegin(KEY, record(2L, "PENDING"), TTL);
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            release.countDown();
            boolean left = first.get(15, TimeUnit.SECONDS);
            boolean right = second.get(15, TimeUnit.SECONDS);
            assertTrue(left != right);
            assertEquals(left ? 1L : 2L, store.get(KEY).getExecId());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_webhook_idempotency", Integer.class));
        }
    }

    private static IdempotencyRecord record(long id, String status) {
        var record = new IdempotencyRecord();
        record.setTraceId("trace-" + id);
        record.setExecId(id);
        record.setStatus(status);
        record.setChainName("orders");
        if ("SUCCEEDED".equals(status)) {
            record.setSuccess(true);
            record.setMessage("completed");
            record.setDurationMs(17L);
        }
        return record;
    }
}
