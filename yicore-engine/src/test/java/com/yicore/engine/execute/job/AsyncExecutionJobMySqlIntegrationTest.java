/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.mapper.YcExecutionJobMapper;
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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Exercises service transaction visibility using two real MySQL transactions. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class AsyncExecutionJobMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final String SCHEMA = "yc_async_job_it_" + UUID.randomUUID().toString().replace("-", "");
    private static AnnotationConfigApplicationContext context;
    private static volatile CountDownLatch initialReaders;
    private static boolean created;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            try (var result = statement.executeQuery("SELECT VERSION()")) {
                assertTrue(result.next());
                assertTrue(result.getString(1).startsWith("8."));
            }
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

    @ParameterizedTest
    @ValueSource(ints = {Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_READ_COMMITTED})
    void concurrentRequestsReplayTheCommittedWinner(int isolation) throws Exception {
        initialReaders = new CountDownLatch(2);
        String dedupKey = Integer.toString(isolation).repeat(64);
        AsyncExecutionEnvelope envelope = new AsyncExecutionEnvelope("orders", Map.of("orderId", "synthetic"),
                "same-request", dedupKey, "/callback", "consumer", InteractionCryptoSuite.RSA_AES,
                "synthetic-fingerprint", Instant.now(), null, null, 1L);
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        transactions.setIsolationLevel(isolation);
        transactions.setTimeout(15);
        AsyncExecutionJobService service = context.getBean(AsyncExecutionJobService.class);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> transactions.execute(status -> service.enqueue(envelope)));
            var second = executor.submit(() -> transactions.execute(status -> service.enqueue(envelope)));
            AsyncExecutionJobView left = first.get(20, TimeUnit.SECONDS);
            AsyncExecutionJobView right = second.get(20, TimeUnit.SECONDS);
            assertNotNull(left);
            assertNotNull(right);
            assertEquals(left.execId(), right.execId());
            assertEquals(left.traceId(), right.traceId());
            assertTrue(left.idempotentReplay() != right.idempotentReplay());
            assertEquals(1, new JdbcTemplate(context.getBean(DataSource.class)).queryForObject(
                    "SELECT COUNT(*) FROM yc_execution_job WHERE dedup_key=?", Integer.class, dedupKey));
        } finally {
            initialReaders = null;
        }
    }

    @BeforeEach
    void resetJobsAndCapacity() {
        new JdbcTemplate(context.getBean(DataSource.class)).update("DELETE FROM yc_execution_job");
        ExecutionProperties properties = context.getBean(ExecutionProperties.class);
        properties.getAsync().setMaxPendingJobs(10000);
        properties.getAsync().setMaxPendingJobsPerConsumer(1000);
    }

    @ParameterizedTest
    @ValueSource(ints = {Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_READ_COMMITTED})
    void concurrentAcceptanceUsesCurrentCountAndNeverExceedsGlobalLimit(int isolation) throws Exception {
        ExecutionProperties properties = context.getBean(ExecutionProperties.class);
        properties.getAsync().setMaxPendingJobs(1);
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        transactions.setIsolationLevel(isolation);
        transactions.setTimeout(15);
        CountDownLatch snapshots = new CountDownLatch(2);
        AsyncExecutionJobService service = context.getBean(AsyncExecutionJobService.class);
        java.util.concurrent.Callable<Boolean> submit = () -> {
            try {
                return transactions.execute(status -> {
                    jdbc.queryForObject("SELECT COUNT(*) FROM yc_execution_job", Long.class);
                    snapshots.countDown();
                    try {
                        assertTrue(snapshots.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                    service.enqueue(unkeyedEnvelope("consumer"));
                    return true;
                });
            } catch (EnginePlatformException failure) {
                assertEquals(EngineErrorCode.EXECUTION_CAPACITY_EXCEEDED, failure.code());
                return false;
            }
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(submit);
            var second = executor.submit(submit);
            assertTrue(first.get(20, TimeUnit.SECONDS) != second.get(20, TimeUnit.SECONDS));
        }
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_execution_job", Long.class));
        jdbc.update("UPDATE yc_execution_job SET status='CANCELLED'");
        service.enqueue(unkeyedEnvelope("consumer"));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM yc_execution_job WHERE status='QUEUED'", Long.class));
    }

    @Test
    void consumerCapacityDoesNotBlockAnotherConsumer() {
        context.getBean(ExecutionProperties.class).getAsync().setMaxPendingJobsPerConsumer(1);
        AsyncExecutionJobService service = context.getBean(AsyncExecutionJobService.class);
        service.enqueue(unkeyedEnvelope("consumer-a"));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(unkeyedEnvelope("consumer-a")));

        assertEquals(EngineErrorCode.EXECUTION_CAPACITY_EXCEEDED, failure.code());
        assertNotNull(service.enqueue(unkeyedEnvelope("consumer-b")));
    }

    private static AsyncExecutionEnvelope unkeyedEnvelope(String consumer) {
        return new AsyncExecutionEnvelope("orders", Map.of("orderId", "synthetic"),
                null, null, "/callback", consumer, InteractionCryptoSuite.RSA_AES,
                "synthetic-fingerprint", Instant.now(), null, null, 1L);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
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
        ExecutionProperties executionProperties() {
            return new ExecutionProperties();
        }

        @Bean
        AsyncExecutionJobService service(SqlSessionFactory factory, ExecutionProperties properties) throws Exception {
            MapperFactoryBean<YcExecutionJobMapper> mapperFactory = new MapperFactoryBean<>(YcExecutionJobMapper.class);
            mapperFactory.setSqlSessionFactory(factory);
            mapperFactory.afterPropertiesSet();
            YcExecutionJobMapper delegate = mapperFactory.getObject();
            YcExecutionJobMapper mapper = (YcExecutionJobMapper) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{YcExecutionJobMapper.class}, (proxy, method, args) -> {
                        Object result;
                        try {
                            result = method.invoke(delegate, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                        // Freeze both initial consistent reads before either insert. All SQL is real.
                        CountDownLatch barrier = initialReaders;
                        if (method.getName().equals("selectByDedupKey") && result == null && barrier != null) {
                            barrier.countDown();
                            assertTrue(barrier.await(5, TimeUnit.SECONDS));
                        }
                        return result;
                    });
            byte[] key = new byte[32];
            java.util.Arrays.fill(key, (byte) 1);
            var codec = new AsyncExecutionPayloadCodec(new ObjectMapper().findAndRegisterModules(),
                    new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(key)));
            MapperFactoryBean<com.yicore.engine.mapper.YcWebhookIdempotencyMapper> idempotencyFactory =
                    new MapperFactoryBean<>(com.yicore.engine.mapper.YcWebhookIdempotencyMapper.class);
            idempotencyFactory.setSqlSessionFactory(factory);
            idempotencyFactory.afterPropertiesSet();
            var configuredService = new AsyncExecutionJobService(mapper, codec, properties,
                    new com.yicore.engine.execute.DbYcIdempotencyStore(idempotencyFactory.getObject()));
            var admission = org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
            org.mockito.Mockito.when(admission.deployedVersion(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                    .thenReturn(new com.yicore.engine.security.ExecutionAdmission.Deployment("1", "hash-1"));
            configuredService.setAdmission(admission);
            return configuredService;
        }
    }
}
