/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.callback.InteractionCallbackTargetPolicy;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.domain.YcInteractionOwnKey;
import com.yicore.engine.interaction.mapper.YcInteractionConsumerMapper;
import com.yicore.engine.interaction.mapper.YcInteractionOwnKeyMapper;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class InteractionOwnKeyMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yicore_key_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final InteractionCryptoSuite SUITE = InteractionCryptoSuite.SM2_SM4;
    private static YcInteractionConsumerMapper consumers;
    private static YcInteractionOwnKeyMapper keys;
    private static InteractionCryptoService crypto;
    private static InteractionMasterKeyCipher cipher;
    private static InteractionKeyPair pair;
    private static InteractionOwnKeyService service;
    private static TransactionTemplate transactions;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void createIsolatedSchema() throws Exception {
        try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + SCHEMA + "` CHARACTER SET utf8mb4");
            statement.execute("USE `" + SCHEMA + "`");
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            statement.execute(Files.readString(root.resolve("yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));
        }
        var dataSource = new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD);
        jdbc = new JdbcTemplate(dataSource);
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setEnvironment(new Environment("keys", new SpringManagedTransactionFactory(), dataSource));
        configuration.addMapper(YcInteractionConsumerMapper.class);
        configuration.addMapper(YcInteractionOwnKeyMapper.class);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(configuration));
        consumers = sessions.getMapper(YcInteractionConsumerMapper.class);
        keys = sessions.getMapper(YcInteractionOwnKeyMapper.class);
        crypto = new InteractionCryptoService(new ObjectMapper());
        cipher = new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(new byte[32]));
        pair = crypto.generateKeyPair(SUITE);
        service = new InteractionOwnKeyService(keys, consumers, crypto, cipher, jdbc, new ObjectMapper());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @BeforeEach
    void clearTables() {
        jdbc.update("DELETE FROM yc_audit_log");
        keys.delete(new LambdaQueryWrapper<>());
        consumers.delete(new LambdaQueryWrapper<>());
    }

    @AfterAll
    static void dropIsolatedSchema() throws Exception {
        try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + SCHEMA + "`");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void refusesUnknownAndDeletedConsumers(boolean importing) {
        assertCode(() -> write(service, request("unknown"), importing), EngineErrorCode.RESOURCE_NOT_FOUND);
        var consumer = consumer("deleted");
        transactions.executeWithoutResult(status -> consumerService(service).delete(consumer.getId()));
        assertCode(() -> write(service, request("deleted"), importing), EngineErrorCode.RESOURCE_NOT_FOUND);
        assertThat(keys.selectCount(new LambdaQueryWrapper<>())).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void storesTheCanonicalConsumerCodeFromTheDatabase(boolean importing) {
        consumer("MixedCase");
        var generated = write(service, request(" mixedcase "), importing);
        assertThat(generated.getScopeRef()).isEqualTo("MixedCase");
        assertThat(keys.selectList(new LambdaQueryWrapper<>())).singleElement()
                .extracting(YcInteractionOwnKey::getScopeRef).isEqualTo("MixedCase");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletionWinningTheConsumerLockPreventsKeyRecreation(boolean importing) throws Exception {
        var consumer = consumer("delete-first");
        var removed = new CountDownLatch(1);
        var commitDeletion = new CountDownLatch(1);
        var deletingKeys = spy(service);
        doAnswer(call -> {
            call.callRealMethod();
            removed.countDown();
            await(commitDeletion);
            return null;
        }).when(deletingKeys).deleteConsumerKeys("delete-first");
        try (var workers = Executors.newFixedThreadPool(2)) {
            var deletion = workers.submit(() -> transactions.executeWithoutResult(
                    status -> consumerService(deletingKeys).delete(consumer.getId())));
            await(removed);
            var writeStarted = new CountDownLatch(1);
            var creation = workers.submit(() -> {
                writeStarted.countDown();
                try {
                    write(service, request("delete-first"), importing);
                    return true;
                } catch (EnginePlatformException expected) {
                    assertThat(expected.code()).isEqualTo(EngineErrorCode.RESOURCE_NOT_FOUND);
                    return false;
                }
            });
            await(writeStarted);
            try {
                assertThrows(TimeoutException.class, () -> creation.get(300, TimeUnit.MILLISECONDS));
            } finally {
                commitDeletion.countDown();
            }
            deletion.get(10, TimeUnit.SECONDS);
            assertThat(creation.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            commitDeletion.countDown();
        }
        assertThat(keys.selectCount(new LambdaQueryWrapper<>())).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keyCreationWinningTheConsumerLockIsCleanedByTheWaitingDeletion(boolean importing) throws Exception {
        var consumer = consumer("create-first");
        var encrypting = new CountDownLatch(1);
        var finishCreation = new CountDownLatch(1);
        var delayedCipher = spy(cipher);
        doAnswer(call -> {
            encrypting.countDown();
            await(finishCreation);
            return call.callRealMethod();
        }).when(delayedCipher).encrypt(any(byte[].class));
        var creatingKeys = new InteractionOwnKeyService(keys, consumers, crypto, delayedCipher, jdbc, new ObjectMapper());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var creation = workers.submit(() -> write(creatingKeys, request("create-first"), importing));
            await(encrypting);
            var deletionStarted = new CountDownLatch(1);
            var deletion = workers.submit(() -> transactions.executeWithoutResult(status -> {
                consumers.selectById(consumer.getId()); // Establish an older REPEATABLE READ snapshot.
                deletionStarted.countDown();
                consumerService(service).delete(consumer.getId());
            }));
            await(deletionStarted);
            try {
                assertThrows(TimeoutException.class, () -> deletion.get(300, TimeUnit.MILLISECONDS));
            } finally {
                finishCreation.countDown();
            }
            creation.get(10, TimeUnit.SECONDS);
            deletion.get(10, TimeUnit.SECONDS);
        } finally {
            finishCreation.countDown();
        }
        assertThat(consumers.selectById(consumer.getId()).getDelFlag()).isEqualTo("2");
        assertThat(keys.selectCount(new LambdaQueryWrapper<>())).isZero();
    }

    @Test
    void versionChangesOnIdenticalImportAndRejectsEveryStaleMutation() {
        var initial = write(service, globalRequest(), true);
        var replacement = globalRequest();
        replacement.setExpectedKeyVersion(initial.getKeyVersion());
        var current = write(service, replacement, true);
        assertThat(current.getKeyFingerprint()).isEqualTo(initial.getKeyFingerprint());
        assertThat(current.getKeyVersion()).isNotEqualTo(initial.getKeyVersion());
        assertCode(() -> write(service, replacement, false), EngineErrorCode.CONCURRENT_MODIFICATION);
        assertCode(() -> write(service, replacement, true), EngineErrorCode.CONCURRENT_MODIFICATION);
        assertCode(() -> write(service, globalRequest(), false), EngineErrorCode.CONCURRENT_MODIFICATION);
        assertCode(() -> write(service, globalRequest(), true), EngineErrorCode.CONCURRENT_MODIFICATION);
        assertCode(() -> transactions.executeWithoutResult(status -> service.delete(
                InteractionScopeType.GLOBAL, "GLOBAL", SUITE, initial.getKeyVersion())),
                EngineErrorCode.CONCURRENT_MODIFICATION);
        assertThat(service.status(InteractionScopeType.GLOBAL, "GLOBAL", SUITE).getKeyVersion())
                .isEqualTo(current.getKeyVersion());
        transactions.executeWithoutResult(status -> service.delete(
                InteractionScopeType.GLOBAL, "GLOBAL", SUITE, current.getKeyVersion()));
        var recreated = write(service, globalRequest(), true);
        assertThat(recreated.getKeyVersion()).isNotEqualTo(current.getKeyVersion());
        replacement.setExpectedKeyVersion(current.getKeyVersion());
        assertCode(() -> write(service, replacement, true), EngineErrorCode.CONCURRENT_MODIFICATION);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentWritersWithTheSameObservedStateHaveExactlyOneWinner(boolean replacing) throws Exception {
        String observedVersion = replacing ? write(service, globalRequest(), true).getKeyVersion() : null;
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> action = () -> {
                try {
                    return transactions.execute(status -> {
                        service.status(InteractionScopeType.GLOBAL, "GLOBAL", SUITE);
                        try {
                            start.await(10, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                        var request = globalRequest();
                        request.setExpectedKeyVersion(observedVersion);
                        service.importKey(request);
                        return true;
                    });
                } catch (EnginePlatformException expected) {
                    assertThat(expected.code()).isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION);
                    return false;
                }
            };
            var first = workers.submit(action);
            var second = workers.submit(action);
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(keys.selectCount(new LambdaQueryWrapper<>())).isEqualTo(1);
    }

    @Test
    void keyLifecycleHasDurableMetadataWithoutKeyMaterial() throws Exception {
        var actor = new LoginUser(); actor.setUserId(991L); actor.setUserName("key-operator"); actor.setTenantId(77L); actor.setSuperAdmin(true);
        SecurityContext.set(actor);
        try {
            var initial = write(service, globalRequest(), false);
            var replacement = globalRequest(); replacement.setExpectedKeyVersion(initial.getKeyVersion());
            var imported = write(service, replacement, true);
            transactions.executeWithoutResult(status -> service.delete(InteractionScopeType.GLOBAL, "GLOBAL", SUITE, imported.getKeyVersion()));
            var events = jdbc.queryForList("SELECT * FROM yc_audit_log ORDER BY id");
            assertThat(events).hasSize(3);
            assertThat(events.stream().map(e -> e.get("action_code"))).containsExactly("interaction:key:generate", "interaction:key:import", "interaction:key:delete");
            for (var event : events) {
                assertThat(event.get("actor_id")).isEqualTo(991L);
                assertThat(event.get("actor_name")).isEqualTo("key-operator");
                assertThat(event.get("tenant_id")).isEqualTo(1L);
                String detail = (String) event.get("detail_json");
                assertThat(detail).doesNotContain("PRIVATE KEY", "PUBLIC KEY", initial.getPrivateKeyPem(), imported.getPrivateKeyPem());
            }
            var json = new ObjectMapper();
            var rotated = json.readTree((String) events.get(1).get("detail_json"));
            assertThat(rotated.path("oldVersion").asText()).isEqualTo(initial.getKeyVersion());
            assertThat(rotated.path("oldFingerprint").asText()).isEqualTo(initial.getKeyFingerprint());
            assertThat(rotated.path("newVersion").asText()).isEqualTo(imported.getKeyVersion());
            assertThat(rotated.path("newFingerprint").asText()).isEqualTo(imported.getKeyFingerprint());
            assertThat(json.readTree((String) events.get(2).get("detail_json")).path("oldFingerprint").asText()).isEqualTo(imported.getKeyFingerprint());
        } finally { SecurityContext.clear(); }
    }

    @Test
    void consumerDeletionRetainsKeyAuditInTheResourceTenant() {
        var consumer = consumer("audit-consumer");
        jdbc.update("UPDATE yc_interaction_consumer SET tenant_id = 42 WHERE id = ?", consumer.getId());
        write(service, request("audit-consumer"), true);
        transactions.executeWithoutResult(status -> consumerService(service).delete(consumer.getId()));
        var events = jdbc.queryForList("SELECT tenant_id, action_code, detail_json FROM yc_audit_log ORDER BY id");
        assertThat(events).hasSize(2);
        assertThat(events.stream().map(e -> e.get("tenant_id"))).containsOnly(42L);
        assertThat(events.getLast().get("action_code")).isEqualTo("interaction:key:delete");
        assertThat((String) events.getLast().get("detail_json")).contains("audit-consumer");
    }

    @Test
    void auditFailureRollsBackTheKeyMutation() {
        jdbc.execute("ALTER TABLE yc_audit_log ADD CONSTRAINT reject_key_generation CHECK (action_code <> 'interaction:key:generate')");
        try {
            assertThatThrownBy(() -> write(service, globalRequest(), false)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(keys.selectCount(new LambdaQueryWrapper<>())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log", Long.class)).isZero();
        } finally { jdbc.execute("ALTER TABLE yc_audit_log DROP CHECK reject_key_generation"); }
    }

    private static InteractionGeneratedKeyView write(
            InteractionOwnKeyService target, InteractionKeyRequest request, boolean importing) {
        return transactions.execute(status -> importing ? target.importKey(request) : target.generate(request));
    }

    private static InteractionConsumerService consumerService(InteractionOwnKeyService ownKeys) {
        var configuredService = new InteractionConsumerService(consumers, ownKeys, crypto, mock(InteractionCallbackTargetPolicy.class));
        configuredService.setAccess(com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        configuredService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        return configuredService;
    }

    private static YcInteractionConsumer consumer(String code) {
        var consumer = new YcInteractionConsumer(); consumer.setTenantId(1L);
        consumer.setId(IdUtil.getSnowflakeNextId());
        consumer.setConsumerCode(code);
        consumer.setConsumerName(code);
        consumer.setCryptoSuite(SUITE.name());
        consumer.setCallbackOrigin("https://callback.example.com");
        consumer.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(pair.publicKey()));
        consumer.setConsumerKeyFingerprint(InteractionPemCodec.fingerprint(pair.publicKey()));
        consumer.setEnable(1);
        consumer.setRevision(0);
        consumer.setDelFlag("0");
        consumers.insert(consumer);
        return consumer;
    }

    private static InteractionKeyRequest request(String code) {
        var request = new InteractionKeyRequest();
        request.setScopeType(InteractionScopeType.CONSUMER);
        request.setScopeRef(code);
        request.setCryptoSuite(SUITE);
        request.setPublicKeyPem(InteractionPemCodec.publicKeyPem(pair.publicKey()));
        request.setPrivateKeyPem(InteractionPemCodec.privateKeyPem(pair.privateKey()));
        return request;
    }

    private static InteractionKeyRequest globalRequest() {
        var request = request("GLOBAL");
        request.setScopeType(InteractionScopeType.GLOBAL);
        return request;
    }

    private static void assertCode(Runnable operation, EngineErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(EnginePlatformException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }
}
