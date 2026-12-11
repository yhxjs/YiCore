/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.yicore.engine.authoring.IrReferenceIndexProjector;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcRefIndexMapper;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.script.ScriptVersionService;
import com.yicore.engine.service.impl.YcScriptServiceImpl;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.ir.IrDocument;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class ReferenceLifecycleMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static final String SCHEMA = "yicore_reference_lifecycle_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final AtomicLong IDS = new AtomicLong(10000);
    private static YcScriptMapper scripts;
    private static YcRefIndexMapper references;
    private static TransactionTemplate transactions;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void createIsolatedSchema() throws Exception {
        try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + SCHEMA + "`");
            statement.execute("USE `" + SCHEMA + "`");
            Path root = Path.of("").toAbsolutePath();
            if (!Files.isDirectory(root.resolve("yicore-server"))) root = root.getParent();
            statement.execute(Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));


        }
        var source = new DriverManagerDataSource(ADMIN_URL + SCHEMA + OPTIONS, USER, PASSWORD);
        jdbc = new JdbcTemplate(source);
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setEnvironment(new Environment("references", new SpringManagedTransactionFactory(), source));
        configuration.addMapper(YcScriptMapper.class);
        configuration.addMapper(YcRefIndexMapper.class);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(configuration));
        scripts = sessions.getMapper(YcScriptMapper.class);
        references = sessions.getMapper(YcRefIndexMapper.class);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transactions.setTimeout(15);
    }

    @AfterAll
    static void dropIsolatedSchema() throws Exception {
        try (var connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + SCHEMA + "`");
        }
    }

    @ParameterizedTest
    @CsvSource({"SCRIPT,1", "SCRIPT,2"})
    void deletionWinningTheLockRejectsNewReferences(String type, int resourceCount) throws Exception {
        List<Resource> targets = seed(type, resourceCount);
        var checked = new CountDownLatch(1);
        var finishDeletion = new CountDownLatch(1);
        var guard = spy(new RetainedVersionReferenceService(references));
        doAnswer(call -> {
            call.callRealMethod();
            checked.countDown();
            await(finishDeletion);
            return null;
        }).when(guard).assertNotReferenced(eq(type), any(Collection.class));
        var projector = new IrReferenceIndexProjector(references);
        long owner = IDS.incrementAndGet();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var deletion = workers.submit(() -> transactions.executeWithoutResult(
                    status -> delete(type, targets, guard)));
            await(checked);
            var creation = workers.submit(() -> attempt(() -> projector.projectVersionIndex(
                    owner, "new-owner", 1, document(type, targets)), EngineErrorCode.CONCURRENT_MODIFICATION));
            try {
                assertThat(creation.get(5, TimeUnit.SECONDS)).isFalse();
            } finally {
                finishDeletion.countDown();
            }
            deletion.get(10, TimeUnit.SECONDS);
            assertThat(attempt(() -> projector.projectVersionIndex(owner, "new-owner", 1,
                    document(type, targets)), EngineErrorCode.RESOURCE_NOT_FOUND)).isFalse();
        } finally {
            finishDeletion.countDown();
        }
        for (Resource target : targets) assertThat(deleted(type, target)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM yc_ref_index WHERE chain_id = ?", Long.class, owner)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"SCRIPT,1", "SCRIPT,2"})
    void referenceWinningTheLockRejectsDeletionDespiteOlderSnapshot(String type, int resourceCount) throws Exception {
        List<Resource> targets = seed(type, resourceCount);
        var written = new CountDownLatch(1);
        var snapshot = new CountDownLatch(1);
        var commitReference = new CountDownLatch(1);
        var projector = new IrReferenceIndexProjector(references);
        long owner = IDS.incrementAndGet();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var creation = workers.submit(() -> transactions.executeWithoutResult(status -> {
                projector.projectVersionIndex(owner, "retained-owner", 1, document(type, targets));
                written.countDown();
                await(commitReference);
            }));
            await(written);
            var deletion = workers.submit(() -> attempt(() -> {
                jdbc.queryForObject("SELECT COUNT(*) FROM yc_ref_index", Long.class);
                snapshot.countDown();
                delete(type, targets, new RetainedVersionReferenceService(references));
            }, EngineErrorCode.VALIDATION_FAILED));
            try {
                await(snapshot);
                assertThrows(TimeoutException.class, () -> deletion.get(300, TimeUnit.MILLISECONDS));
            } finally {
                commitReference.countDown();
            }
            creation.get(10, TimeUnit.SECONDS);
            assertThat(deletion.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            commitReference.countDown();
        }
        for (Resource target : targets) assertThat(deleted(type, target)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM yc_ref_index WHERE chain_id = ?", Long.class, owner))
                .isEqualTo(resourceCount);
    }



    private static boolean attempt(Runnable action, EngineErrorCode expected) {
        try {
            transactions.executeWithoutResult(status -> action.run());
            return true;
        } catch (EnginePlatformException failure) {
            assertThat(failure.code()).isEqualTo(expected);
            return false;
        }
    }

    private static void delete(String type, List<Resource> targets, RetainedVersionReferenceService guard) {
        // Reverse order exercises the service's batch lock ordering rather than the caller's order.
        List<Long> ids = targets.reversed().stream().map(Resource::id).toList();
        if (type.equals("SCRIPT")) {
            var service = new YcScriptServiceImpl(scripts, mock(RegistryClusterSyncPublisherPort.class),
                    new YcRefIndexServiceImpl(references, com.yicore.engine.security.ResourceAccessTestSupport.allowAll()), mock(ScriptVersionService.class), org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class), guard);
            service.deleteByIds(ids);
        }
    }

    private static List<Resource> seed(String type, int count) {
        List<Resource> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long id = IDS.incrementAndGet();
            String code = "resource-" + id;
            if (type.equals("SCRIPT")) {
                jdbc.update("INSERT INTO yc_script_version (id,script_id,version_no,action,language,source,source_hash) "
                        + "VALUES (?,?,1,'CREATE','groovy','return 1',?)", id, id, "a".repeat(64));
                jdbc.update("INSERT INTO yc_script (id,script_code,language,script_data,source_hash,draft_version_no) "
                        + "VALUES (?,?,'groovy','return 1',?,1)", id, code, "a".repeat(64));
            }
            result.add(new Resource(id, code));
        }
        return result;
    }

    private static boolean deleted(String type, Resource target) {
        String flag = scripts.selectById(target.id()).getDelFlag();
        return "2".equals(flag);
    }

    private static IrDocument document(String type, List<Resource> targets) {
        List<String> children = targets.reversed().stream().map(target -> "{\"id\":\"n" + target.id() + "\",\"type\":\"SCRIPT\",\"language\":\"groovy\",\"scriptRef\":{\"scriptCode\":\""
                    + target.code() + "\",\"version\":\"1\",\"functionLibraryVersion\":\"none\"},\"inputMap\":{},\"outputMap\":{}}"
)
                .toList();
        return IrCodec.shared().decode("""
                {"schemaVersion":"1.1","chain":{"code":"owner","name":"Owner","version":"1",
                "root":{"id":"root","type":"THEN","children":[%s]},"variables":[]},
                "limits":{"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,
                "maxNodeExecutions":10000,"maxContextBytes":10485760},
                "ui":{"positions":{"root":{"x":0,"y":0},%s},"viewport":{"x":0,"y":0,"zoom":1}}}
                """.formatted(String.join(",", children), targets.stream()
                        .map(target -> "\"n" + target.id() + "\":{\"x\":0,\"y\":0}")
                        .collect(java.util.stream.Collectors.joining(","))));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }

    private record Resource(long id, String code) { }
}
