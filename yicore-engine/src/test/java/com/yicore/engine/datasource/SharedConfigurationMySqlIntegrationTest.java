/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.callback.InteractionCallbackTargetPolicy;
import com.yicore.engine.interaction.config.InteractionConsumerRequest;
import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.mapper.YcInteractionConsumerMapper;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class SharedConfigurationMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yicore_shared_config_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static YcInteractionConsumerMapper consumers;
    private static TransactionTemplate transactions;

    @BeforeAll
    static void createIsolatedSchemaAndMappers() throws Exception {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + SCHEMA + "` CHARACTER SET utf8mb4");
            statement.execute("USE `" + SCHEMA + "`");
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            statement.execute(Files.readString(root.resolve("yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));
        }
        var dataSource = new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD);
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setEnvironment(new Environment("shared-config", new SpringManagedTransactionFactory(), dataSource));
        configuration.addMapper(YcInteractionConsumerMapper.class);
        var pagination = new MybatisPlusInterceptor();
        pagination.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        configuration.addInterceptor(pagination);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(configuration));
        consumers = sessions.getMapper(YcInteractionConsumerMapper.class);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @AfterAll
    static void dropIsolatedSchema() throws Exception {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + SCHEMA + "`");
        }
    }



    @Test
    void disablingConsumerRejectsOldFormWithoutRestoringItsKeyOrState() {
        var crypto = new InteractionCryptoService(new ObjectMapper());
        var policy = mock(InteractionCallbackTargetPolicy.class);
        when(policy.validateAndNormalizeOrigin(anyString())).thenReturn("https://callback.example.com");
        var consumerService = new InteractionConsumerService(consumers, mock(InteractionOwnKeyService.class), crypto, policy);
        consumerService.setAccess(com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        consumerService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        var request = new InteractionConsumerRequest();
        request.setConsumerCode("consumer-cas");
        request.setConsumerName("Consumer CAS");
        request.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        request.setCallbackOrigin("https://callback.example.com");
        request.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES).publicKey()));
        request.setEnable(1);
        var created = transactions.execute(status -> consumerService.create(request));
        request.setRevision(created.getRevision());
        transactions.executeWithoutResult(status -> consumerService.setEnabled(created.getId(), 0, created.getRevision()));
        request.setConsumerName("Stale edit");
        request.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES).publicKey()));

        assertThatThrownBy(() -> transactions.execute(status -> consumerService.update(created.getId(), request)))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        error -> assertThat(error.code()).isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));

        var stored = consumers.selectById(created.getId());
        assertThat(stored.getEnable()).isZero();
        assertThat(stored.getRevision()).isEqualTo(1);
        assertThat(stored.getConsumerName()).isEqualTo("Consumer CAS");
        assertThat(stored.getConsumerPublicKey()).isEqualTo(created.getConsumerPublicKey());

        request.setRevision(1);
        request.setEnable(0);
        var updated = transactions.execute(status -> consumerService.update(created.getId(), request));
        assertThat(updated.getRevision()).isEqualTo(2);
        assertThat(consumers.selectById(created.getId()).getConsumerPublicKey())
                .isEqualTo(request.getConsumerPublicKey());
        assertThatThrownBy(() -> consumerService.setEnabled(created.getId(), 1, 1))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        error -> assertThat(error.code()).isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));
    }


}
