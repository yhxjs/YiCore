/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Reproduces duplicate-key recovery with two real transaction snapshots. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class CallbackDeliveryMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final String SCHEMA = "yc_callback_it_" + UUID.randomUUID().toString().replace("-", "");
    private static boolean created;
    private static DriverManagerDataSource dataSource;
    private static SqlSessionFactory factory;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + SCHEMA);
            created = true;
            statement.execute("USE " + SCHEMA);
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            statement.execute(Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));
        }
        dataSource = new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD);
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        var factoryBean = new SqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        factory = factoryBean.getObject();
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

    @ParameterizedTest
    @ValueSource(ints = {Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_READ_COMMITTED})
    void concurrentEnqueuesReturnTheCommittedWinner(int isolation) throws Exception {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM yc_callback_delivery");
        var mapperFactory = new MapperFactoryBean<>(YcCallbackDeliveryMapper.class);
        mapperFactory.setSqlSessionFactory(factory);
        mapperFactory.afterPropertiesSet();
        YcCallbackDeliveryMapper delegate = mapperFactory.getObject();
        var initialReaders = new CountDownLatch(2);
        var mapper = (YcCallbackDeliveryMapper) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{YcCallbackDeliveryMapper.class}, (proxy, method, args) -> {
                    Object result;
                    try {
                        result = method.invoke(delegate, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                    // Both transactions establish an empty consistent snapshot before inserting.
                    if (method.getName().equals("selectByExecution") && result == null) {
                        initialReaders.countDown();
                        assertTrue(initialReaders.await(5, TimeUnit.SECONDS));
                    }
                    return result;
                });
        var codec = new CallbackDeliveryPayloadCodec(new ObjectMapper().findAndRegisterModules(),
                new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(new byte[32])));
        var service = new CallbackDeliveryService(mapper, codec, mock(CallbackDeliveryLogMirror.class),
                new ExecutionProperties(), Clock.systemUTC());
        var envelope = CallbackDeliveryPayloadCodecTest.envelope();
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transactions.setIsolationLevel(isolation);
        transactions.setTimeout(15);
        java.util.concurrent.Callable<YcCallbackDelivery> enqueue = () -> transactions.execute(status ->
                service.enqueue(CallbackDeliverySource.SYNC, envelope.context(), envelope.callbackPath(),
                        envelope.payload(), envelope.payload().getExecId()));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(enqueue);
            var second = executor.submit(enqueue);
            YcCallbackDelivery left = first.get(20, TimeUnit.SECONDS);
            YcCallbackDelivery right = second.get(20, TimeUnit.SECONDS);
            assertNotNull(left);
            assertNotNull(right);
            assertEquals(left.getDeliveryId(), right.getDeliveryId());
            assertEquals(left.getDeliveryKey(), right.getDeliveryKey());
            assertEquals("PENDING", right.getStatus());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_callback_delivery", Integer.class));
        }
    }
}
