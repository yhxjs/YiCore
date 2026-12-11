/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.IdempotencyRecord;
import com.yicore.engine.execute.YcIdempotencyStore;
import com.yicore.engine.execute.job.AsyncExecutionEnvelope;
import com.yicore.engine.execute.job.AsyncExecutionJobService;
import com.yicore.engine.execute.job.AsyncExecutionPayloadCodec;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.mapper.YcWebhookIdempotencyMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uses production storage wiring and real MySQL transactions for both execution modes. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class WebhookModeAdmissionMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final String SCHEMA = "yc_webhook_mode_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final ThreadLocal<Runnable> BEFORE_ADMISSION = new ThreadLocal<>();
    private static final ThreadLocal<Runnable> AFTER_RESERVATION = new ThreadLocal<>();
    private static volatile int isolation = Connection.TRANSACTION_REPEATABLE_READ;
    private static AnnotationConfigApplicationContext context;
    private static boolean created;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + SCHEMA);
            created = true;
            statement.execute("USE " + SCHEMA);
            Path migrations = Path.of(System.getProperty("basedir"))
                    .resolve("src/main/resources/db/migration");
            statement.execute(Files.readString(migrations.resolve("V1__current_schema.sql")));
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
    void resetReservations() {
        isolation = Connection.TRANSACTION_REPEATABLE_READ;
        jdbc().update("DELETE FROM yc_execution_job");
        jdbc().update("DELETE FROM yc_webhook_idempotency");
    }

    @org.junit.jupiter.api.Test
    void outerReadTransactionDoesNotRetainLocksBlockingIndependentReservation() {
        String key = key();
        var outer = new org.springframework.transaction.support.TransactionTemplate(
                context.getBean(DataSourceTransactionManager.class));
        outer.executeWithoutResult(status -> {
            assertEquals(null, context.getBean(YcIdempotencyStore.class).get(key));
            accept(true, key);
        });
        assertSingleReservation(key);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void existingReservationRejectsTheOtherMode(boolean synchronousFirst) {
        String key = key();
        accept(synchronousFirst, key);

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> accept(!synchronousFirst, key));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
        assertSingleReservation(key);
    }

    @ParameterizedTest
    @ValueSource(ints = {Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_READ_COMMITTED})
    void concurrentModesAdmitExactlyOneReservation(int transactionIsolation) throws Exception {
        isolation = transactionIsolation;
        String key = key();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var synchronous = executor.submit(() -> race(true, key, ready, start));
            var asynchronous = executor.submit(() -> race(false, key, ready, start));
            await(ready);
            start.countDown();

            boolean syncAccepted = synchronous.get(15, TimeUnit.SECONDS);
            boolean asyncAccepted = asynchronous.get(15, TimeUnit.SECONDS);
            assertTrue(syncAccepted != asyncAccepted, "Only one execution mode may reserve the key");
        } finally {
            start.countDown();
        }
        assertSingleReservation(key);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void staleRepeatableReadSnapshotStillSeesTheOtherModeWinner(boolean synchronousWinner) throws Exception {
        String key = key();
        CountDownLatch snapshotPinned = new CountDownLatch(1);
        CountDownLatch winnerInserted = new CountDownLatch(1);
        CountDownLatch loserAcquiringLock = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var loser = executor.submit(() -> {
                BEFORE_ADMISSION.set(() -> {
                    // Run inside the production admission transaction, including REQUIRES_NEW.
                    assertEquals(0L, reservationCount(key));
                    snapshotPinned.countDown();
                    await(winnerInserted);
                    loserAcquiringLock.countDown();
                });
                try {
                    return acceptedOrConflicted(!synchronousWinner, key);
                } finally {
                    BEFORE_ADMISSION.remove();
                }
            });
            await(snapshotPinned);
            var winner = executor.submit(() -> {
                AFTER_RESERVATION.set(() -> {
                    winnerInserted.countDown();
                    // Release before the loser obtains the lock; waiting afterwards would deadlock.
                    await(loserAcquiringLock);
                });
                try {
                    accept(synchronousWinner, key);
                } finally {
                    AFTER_RESERVATION.remove();
                }
            });

            winner.get(15, TimeUnit.SECONDS);
            assertFalse(loser.get(15, TimeUnit.SECONDS),
                    "A snapshot from before the winner committed must not permit another reservation");
        } finally {
            winnerInserted.countDown();
            loserAcquiringLock.countDown();
        }
        assertSingleReservation(key);
    }

    private static boolean race(boolean synchronous, String key, CountDownLatch ready, CountDownLatch start) {
        BEFORE_ADMISSION.set(() -> {
            ready.countDown();
            await(start);
        });
        try {
            return acceptedOrConflicted(synchronous, key);
        } finally {
            BEFORE_ADMISSION.remove();
        }
    }

    private static boolean acceptedOrConflicted(boolean synchronous, String key) {
        try {
            accept(synchronous, key);
            return true;
        } catch (EnginePlatformException failure) {
            assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
            return false;
        }
    }

    private static void accept(boolean synchronous, String key) {
        if (synchronous) {
            IdempotencyRecord pending = new IdempotencyRecord();
            pending.setExecId(101L);
            pending.setTraceId("sync-trace");
            pending.setStatus("PENDING");
            pending.setChainName("orders");
            assertTrue(context.getBean(YcIdempotencyStore.class).tryBegin(key, pending, Duration.ofHours(1)));
        } else {
            var envelope = new AsyncExecutionEnvelope("orders", Map.of("orderId", "synthetic"),
                    "same-request", key, "/callback", "consumer", InteractionCryptoSuite.RSA_AES,
                    "synthetic-fingerprint", Instant.now(), null, null, 1L);
            var accepted = context.getBean(AsyncExecutionJobService.class).enqueue(envelope);
            assertNotNull(accepted);
            assertFalse(accepted.idempotentReplay());
        }
    }

    private static String key() {
        return UUID.randomUUID().toString().replace("-", "").repeat(2);
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(context.getBean(DataSource.class));
    }

    private static long reservationCount(String key) {
        return jdbc().queryForObject("SELECT "
                + "(SELECT COUNT(*) FROM yc_execution_job WHERE dedup_key=?) + "
                + "(SELECT COUNT(*) FROM yc_webhook_idempotency WHERE idempotency_key=?)", Long.class, key, key);
    }

    private static void assertSingleReservation(String key) {
        assertEquals(1L, reservationCount(key));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out coordinating admission transactions");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }

    private static <T> T mapper(SqlSessionFactory factory, Class<T> type) throws Exception {
        MapperFactoryBean<T> mapperFactory = new MapperFactoryBean<>(type);
        mapperFactory.setSqlSessionFactory(factory);
        mapperFactory.afterPropertiesSet();
        T delegate = mapperFactory.getObject();
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (method.getName().equals("lockAdmission") && BEFORE_ADMISSION.get() != null) {
                        BEFORE_ADMISSION.get().run();
                    }
                    Object result;
                    try {
                        result = method.invoke(delegate, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                    if ((method.getName().equals("insertQueued") || method.getName().equals("insertIfAbsent"))
                            && Integer.valueOf(1).equals(result) && AFTER_RESERVATION.get() != null) {
                        AFTER_RESERVATION.get().run();
                    }
                    return result;
                }));
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import(IdempotencyStorageConfiguration.class)
    static class TestConfiguration {
        @Bean
        com.yicore.engine.security.ExecutionAdmission admission() {
            // Queue locking uses real SQL; full-context governance tests cover identity checks.
            var admission = org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
            org.mockito.Mockito.when(admission.deployedVersion(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                    .thenReturn(new com.yicore.engine.security.ExecutionAdmission.Deployment("1", "a".repeat(64)));
            return admission;
        }

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD) {
                @Override
                public Connection getConnection() throws SQLException {
                    Connection connection = super.getConnection();
                    connection.setTransactionIsolation(isolation);
                    try (Statement statement = connection.createStatement()) {
                        statement.execute("SET SESSION innodb_lock_wait_timeout = 2");
                    }
                    return connection;
                }
            };
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            var manager = new DataSourceTransactionManager(dataSource);
            manager.setDefaultTimeout(10);
            return manager;
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            var configuration = new org.apache.ibatis.session.Configuration();
            configuration.setMapUnderscoreToCamelCase(true);
            var factory = new SqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }

        @Bean
        YcExecutionJobMapper jobs(SqlSessionFactory factory) throws Exception {
            return mapper(factory, YcExecutionJobMapper.class);
        }

        @Bean
        YcWebhookIdempotencyMapper idempotency(SqlSessionFactory factory) throws Exception {
            return mapper(factory, YcWebhookIdempotencyMapper.class);
        }

        @Bean
        AsyncExecutionJobService service(YcExecutionJobMapper jobs, YcIdempotencyStore store) {
            byte[] key = new byte[32];
            Arrays.fill(key, (byte) 1);
            var codec = new AsyncExecutionPayloadCodec(new ObjectMapper().findAndRegisterModules(),
                    new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(key)));
            var configuredService = new AsyncExecutionJobService(jobs, codec, new ExecutionProperties(), store);
            var admission = org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
            org.mockito.Mockito.lenient().when(admission.deployedVersion(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(new com.yicore.engine.security.ExecutionAdmission.Deployment("1", "hash-1"));
            configuredService.setAdmission(admission);
            return configuredService;
        }
    }
}
