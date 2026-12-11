/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobSyncResult;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.LocalCronJobScheduler;
import com.yicore.common.job.JobScheduler;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcJobTriggerMapper;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.service.impl.YcJobTriggerServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Real database transactions and mapper SQL; only the remote scheduler is controlled. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class JobTriggerSyncMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yc_job_sync_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";
    private static DataSourceTransactionManager manager;
    private static YcJobTriggerMapper mapper;
    private static YcChainMapper chains;
    private static JdbcTemplate jdbc;
    private static boolean created;

    @BeforeAll
    static void createSchema() throws Exception {
        try (var connection = DriverManager.getConnection(URL + OPTIONS, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + SCHEMA);
            created = true;
            statement.execute("USE " + SCHEMA);
            var root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            statement.execute(Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));
        }
        var source = new DriverManagerDataSource(URL + SCHEMA + OPTIONS, USER, PASSWORD);
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setEnvironment(new Environment("job-sync", new SpringManagedTransactionFactory(), source));
        configuration.addMapper(YcJobTriggerMapper.class);
        configuration.addMapper(YcChainMapper.class);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(configuration));
        mapper = sessions.getMapper(YcJobTriggerMapper.class);
        chains = sessions.getMapper(YcChainMapper.class);
        manager = new DataSourceTransactionManager(source);
        jdbc = new JdbcTemplate(source);
    }

    @AfterAll
    static void dropSchema() throws Exception {
        if (created) {
            try (var connection = DriverManager.getConnection(URL + OPTIONS, USER, PASSWORD);
                 var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + SCHEMA);
            }
        }
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM yc_job_trigger");
        jdbc.update("DELETE FROM yc_flow_deployment_history");
        jdbc.update("DELETE FROM yc_flow_deployment");
        jdbc.update("DELETE FROM yc_flow_release_package");
        jdbc.update("DELETE FROM yc_flow_version");
        jdbc.update("DELETE FROM yc_flow_test_case");
        jdbc.update("DELETE FROM yc_chain_draft");
        jdbc.update("DELETE FROM yc_chain");
        jdbc.update("DELETE FROM yc_chain_version");
        jdbc.update("""
                INSERT INTO yc_chain_version (id, chain_id, version_no, action, ir_json,
                    ir_schema_version, compiled_hash)
                VALUES (1, 1, 1, 'PUBLISH', '{}', '1', REPEAT('a', 64))
                """);
        jdbc.update("""
                INSERT INTO yc_chain (id, chain_name, ir_json, ir_schema_version, compiled_hash,
                    draft_version_no, published_version_no, publish_status, enable, del_flag)
                VALUES (1, 'audit', '{}', '1', REPEAT('a', 64), 1, 1, 'PUBLISHED', 1, '0')
                """);
        jdbc.update("""
                INSERT INTO yc_chain_draft (id, chain_code, display_name, revision, document_json,
                    document_hash, create_by, tenant_id)
                VALUES (1, 'audit', 'audit', 1, '{}', REPEAT('b', 64), 1, 1)
                """);
        jdbc.update("""
                INSERT INTO yc_flow_version (chain_id, version_no, draft_revision, display_name, document_json,
                    document_hash, compiler_version, compiled_hash, node_map_json, dependencies_json)
                VALUES (1, 1, 1, 'audit', '{}', REPEAT('b', 64), '1', REPEAT('a', 64), '{}', '[]')
                """);
        jdbc.update("""
                INSERT INTO yc_flow_release_package (chain_id, version_no, compiled_hash, dependency_hash,
                    dependency_manifest_json, package_hash, created_by)
                VALUES (1, 1, REPEAT('a', 64), REPEAT('c', 64), '[]', REPEAT('d', 64), 'test')
                """);
        jdbc.update("""
                INSERT INTO yc_flow_deployment (chain_id, environment_code, version_no, compiled_hash, package_hash, deployed_by)
                VALUES (1, 'production', 1, REPEAT('a', 64), REPEAT('d', 64), 'test')
                """);
        jdbc.update("""
                INSERT INTO yc_job_trigger (id, job_key, chain_id, chain_code, cron, zone_id, params_json,
                    paused, provider, xxl_job_id, sync_status, del_flag)
                VALUES (7, 'concurrent-job', 1, 'audit', '0 0 * * * *', 'UTC', '{}', 0, 'xxl', NULL, 'PENDING', 0)
                """);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentCoordinatorsConvergeWhenAnOldRemoteCallReturnsLast(boolean oldCallFails) throws Exception {
        var enteredOld = new CountDownLatch(1);
        var releaseOld = new CountDownLatch(1);
        var editStarted = new CountDownLatch(1);
        var remoteCron = new AtomicReference<String>();
        var inFlight = new AtomicInteger();
        var peak = new AtomicInteger();
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        when(scheduler.update(any(JobTriggerSpec.class))).thenAnswer(call -> {
            var spec = call.<JobTriggerSpec>getArgument(0);
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                if (spec.getCron().equals("0 0 * * * *")) {
                    enteredOld.countDown();
                    assertTrue(releaseOld.await(10, TimeUnit.SECONDS));
                }
                remoteCron.set(spec.getCron());
                if (oldCallFails && spec.getCron().equals("0 0 * * * *")) {
                    throw new IllegalStateException("old request failed after remote side effect");
                }
                return JobSyncResult.synced(42L);
            } finally {
                inFlight.decrementAndGet();
            }
        });
        var first = coordinator(scheduler);
        var second = coordinator(scheduler);
        var service = new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), second, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var old = workers.submit(() -> first.synchronizeNow(7L));
            assertTrue(enteredOld.await(10, TimeUnit.SECONDS));
            var edit = workers.submit(() -> {
                editStarted.countDown();
                var dto = new YcJobTriggerDTO();
                dto.setId(7L);
                dto.setJobKey("concurrent-job");
                dto.setChainId(1L);
                dto.setCron("0 30 * * * *");
                dto.setProvider("xxl");
                new TransactionTemplate(manager).executeWithoutResult(status -> service.save(dto));
            });
            try {
                assertTrue(editStarted.await(10, TimeUnit.SECONDS));
                try {
                    edit.get(300, TimeUnit.MILLISECONDS);
                } catch (TimeoutException expectedWhileLocked) {
                    // A correct implementation holds the per-row lock until the old call returns.
                }
            } finally {
                releaseOld.countDown();
            }
            old.get(10, TimeUnit.SECONDS);
            edit.get(10, TimeUnit.SECONDS);
        } finally {
            releaseOld.countDown();
        }
        assertEquals("0 30 * * * *", remoteCron.get(), "remote state must match the latest desired configuration");
        assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
        assertEquals(42L, mapper.selectById(7L).getXxlJobId());
        assertEquals(1, peak.get(), "different coordinators must not overlap remote writes for the same row");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "SYNCING"})
    void retriesFailedOrAbandonedClaims(String state) {
        jdbc.update("UPDATE yc_job_trigger SET sync_status=?, update_time=? WHERE id=7", state, oldUpdateTime());
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        when(scheduler.update(any())).thenReturn(JobSyncResult.synced(42L));
        coordinator(scheduler).synchronizeNow(7L);
        assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
        assertEquals(42L, mapper.selectById(7L).getXxlJobId());
        verify(scheduler).update(any());
    }

    @org.junit.jupiter.api.Test
    void retryFromDetachedStartupSnapshotUsesCurrentConfiguration() {
        var detached = mapper.selectById(7L);
        jdbc.update("UPDATE yc_job_trigger SET cron='0 30 * * * *', xxl_job_id=42, sync_status='FAILED' WHERE id=7");
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        when(scheduler.update(any())).thenReturn(JobSyncResult.synced(42L));
        var service = new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), coordinator(scheduler), chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
        new TransactionTemplate(manager).executeWithoutResult(status -> service.retrySync(detached));
        var spec = org.mockito.ArgumentCaptor.forClass(JobTriggerSpec.class);
        verify(scheduler).update(spec.capture());
        assertEquals("0 30 * * * *", spec.getValue().getCron());
        assertEquals(42L, spec.getValue().getXxlJobId());
        assertEquals("0 30 * * * *", mapper.selectById(7L).getCron());
        assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
    }

    @org.junit.jupiter.api.Test
    void reconcilesLateRemoteSideEffectAfterClientTimeoutAndNewSuccessfulSync() {
        var remoteCron = new AtomicReference<String>();
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        when(scheduler.update(any())).thenThrow(new IllegalStateException(
                        "client timed out", new java.net.SocketTimeoutException("client timed out")))
                .thenAnswer(call -> {
                    remoteCron.set(call.<JobTriggerSpec>getArgument(0).getCron());
                    return JobSyncResult.synced(42L);
                });
        var coordinator = coordinator(scheduler);
        coordinator.synchronizeNow(7L);
        assertEquals("FAILED", mapper.selectById(7L).getSyncStatus());
        var service = new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), coordinator, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
        var dto = new YcJobTriggerDTO();
        dto.setId(7L);
        dto.setJobKey("concurrent-job");
        dto.setChainId(1L);
        dto.setCron("0 30 * * * *");
        dto.setProvider("xxl");
        new TransactionTemplate(manager).executeWithoutResult(status -> service.save(dto));
        assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
        assertEquals("0 30 * * * *", remoteCron.get());
        // The Admin server can still finish the old request after its client has timed out.
        remoteCron.set("0 0 * * * *");
        jdbc.update("UPDATE yc_job_trigger SET update_time=? WHERE id=7", oldUpdateTime());
        new JobTriggerSyncReconciler(new JobTriggerSyncRepository(mapper), coordinator,
                new JobTriggerSyncProperties()).reconcile();
        assertEquals("0 30 * * * *", remoteCron.get());
        assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
    }

    @org.junit.jupiter.api.Test
    void rotatesSyncedRowsInBoundedBatchesWithoutReplayingDeletedOrRecentRows() {
        jdbc.update("UPDATE yc_job_trigger SET sync_status='SYNCED', update_time=? WHERE id=7", oldUpdateTime());
        jdbc.update("""
                INSERT INTO yc_job_trigger (id, job_key, chain_id, chain_code, cron, zone_id, params_json,
                    paused, provider, xxl_job_id, sync_status, del_flag, update_time)
                VALUES
                    (8, 'second-job', 1, 'audit', '0 0 * * * *', 'UTC', '{}', 0, 'xxl', 43, 'SYNCED', 0, ?),
                    (9, 'recent-job', 1, 'audit', '0 0 * * * *', 'UTC', '{}', 0, 'xxl', 44, 'SYNCED', 0, ?),
                    (10, 'deleted-job', 1, 'audit', '0 0 * * * *', 'UTC', '{}', 0, 'xxl', 45, 'SYNCED', 1, ?)
                """, oldUpdateTime(), new java.util.Date(), oldUpdateTime());
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.XXL);
        when(scheduler.update(any())).thenAnswer(call ->
                JobSyncResult.synced(call.<JobTriggerSpec>getArgument(0).getXxlJobId()));
        var repository = new JobTriggerSyncRepository(mapper);
        var properties = new JobTriggerSyncProperties();
        properties.setBatchSize(1);
        var coordinator = new JobTriggerSyncCoordinator(repository, scheduler, manager, properties);
        var reconciler = new JobTriggerSyncReconciler(repository, coordinator, properties);

        reconciler.reconcile();
        reconciler.reconcile();
        reconciler.reconcile();

        var specs = org.mockito.ArgumentCaptor.forClass(JobTriggerSpec.class);
        verify(scheduler, times(2)).update(specs.capture());
        assertEquals(java.util.List.of("concurrent-job", "second-job"),
                specs.getAllValues().stream().map(JobTriggerSpec::getJobKey).toList());
        assertNull(new TransactionTemplate(manager).execute(status -> repository.claim(
                10L, new java.util.Date(), new java.util.Date(), new java.util.Date())));
        verify(scheduler, never()).remove(any(JobTriggerSpec.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pause", "delete", "rename"})
    void localStartupSnapshotCannotUndoACommittedMutation(String mutation) throws Exception {
        jdbc.update("UPDATE yc_job_trigger SET provider='local', sync_status='SYNCED' WHERE id=7");
        var snapshotRead = new CountDownLatch(1);
        var mutationCommitted = new CountDownLatch(1);
        try (var scheduler = new LocalCronJobScheduler(spec -> {});
             var workers = Executors.newSingleThreadExecutor()) {
            var coordinator = new JobTriggerSyncCoordinator(new JobTriggerSyncRepository(mapper),
                    scheduler, manager, new JobTriggerSyncProperties());
            var service = new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), coordinator, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
            var startupService = spy(service);
            doAnswer(call -> {
                var snapshot = service.listActiveForSchedule();
                snapshotRead.countDown();
                assertTrue(mutationCommitted.await(10, TimeUnit.SECONDS));
                return snapshot;
            }).when(startupService).listActiveForSchedule();
            var loader = new JobTriggerStartupLoader(startupService, scheduler, coordinator);
            var startup = workers.submit(() -> loader.run(null));
            try {
                assertTrue(snapshotRead.await(10, TimeUnit.SECONDS));
                new TransactionTemplate(manager).executeWithoutResult(status -> {
                    switch (mutation) {
                        case "pause" -> service.pause(7L);
                        case "delete" -> service.delete(7L);
                        case "rename" -> service.save(localRename());
                        default -> throw new AssertionError(mutation);
                    }
                });
            } finally {
                mutationCommitted.countDown();
            }
            startup.get(10, TimeUnit.SECONDS);
            assertTrue(loader.isLocalReady());
            assertFalse(scheduler.isScheduled("concurrent-job"), "the stale startup identity must not be revived");
            assertEquals("rename".equals(mutation), scheduler.isScheduled("renamed-local-job"));
            var persisted = mapper.selectById(7L);
            assertEquals("SYNCED", persisted.getSyncStatus());
            assertEquals("pause".equals(mutation) ? 1 : 0, persisted.getPaused());
            assertEquals("delete".equals(mutation) ? 1 : 0, persisted.getDelFlag());
        } finally {
            mutationCommitted.countDown();
        }
    }

    @org.junit.jupiter.api.Test
    void failedLocalRenameIsPersistedAndReconcilerRemovesThePreviousPlanAfterRecovery() {
        jdbc.update("UPDATE yc_job_trigger SET provider='local', sync_status='SYNCED' WHERE id=7");
        try (var scheduler = spy(new LocalCronJobScheduler(spec -> {}))) {
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(mapper.selectById(7L)));
            doThrow(new IllegalStateException("local scheduler unavailable")).doCallRealMethod()
                    .when(scheduler).update(any());
            var repository = new JobTriggerSyncRepository(mapper);
            var properties = new JobTriggerSyncProperties();
            var coordinator = new JobTriggerSyncCoordinator(repository, scheduler, manager, properties);
            var service = new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), coordinator, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);

            new TransactionTemplate(manager).executeWithoutResult(status -> service.save(localRename()));
            assertEquals("FAILED", mapper.selectById(7L).getSyncStatus());
            assertTrue(mapper.selectById(7L).getSyncMsg().contains("local scheduler unavailable"));
            assertTrue(scheduler.isScheduled("concurrent-job"));
            assertFalse(scheduler.isScheduled("renamed-local-job"));

            jdbc.update("UPDATE yc_job_trigger SET update_time=? WHERE id=7", oldUpdateTime());
            new JobTriggerSyncReconciler(repository, coordinator, properties).reconcile();
            assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
            assertNull(mapper.selectById(7L).getSyncMsg());
            assertFalse(scheduler.isScheduled("concurrent-job"));
            assertTrue(scheduler.isScheduled("renamed-local-job"));

            jdbc.update("UPDATE yc_job_trigger SET update_time=? WHERE id=7", oldUpdateTime());
            assertTrue(repository.findCandidateIds(new java.util.Date(), new java.util.Date(), 10).isEmpty(),
                    "a healthy LOCAL plan must not be rescheduled periodically");
        }
    }

    @org.junit.jupiter.api.Test
    void localCaseOnlyRenameRemovesThePreviousCaseSensitiveSchedulerIdentity() {
        jdbc.update("UPDATE yc_job_trigger SET provider='local', sync_status='SYNCED' WHERE id=7");
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(mapper.selectById(7L)));
            var repository = new JobTriggerSyncRepository(mapper);
            var coordinator = new JobTriggerSyncCoordinator(repository, scheduler, manager,
                    new JobTriggerSyncProperties());
            var service = new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), coordinator, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
            var dto = localRename();
            dto.setJobKey("Concurrent-Job");

            new TransactionTemplate(manager).executeWithoutResult(status -> service.save(dto));

            assertEquals("Concurrent-Job", mapper.selectById(7L).getJobKey());
            assertEquals(7L, repository.findActiveByJobKey("concurrent-job").getId(),
                    "MySQL's case-insensitive lookup resolves the old spelling to the renamed row");
            assertEquals("SYNCED", mapper.selectById(7L).getSyncStatus());
            assertFalse(scheduler.isScheduled("concurrent-job"));
            assertTrue(scheduler.isScheduled("Concurrent-Job"));
            assertEquals(1, scheduler.size());
        }
    }

    @org.junit.jupiter.api.Test
    void concurrentCreatesTranslateTheRealBusinessUniqueKeyViolation() throws Exception {
        var bothChecked = new CountDownLatch(2);
        var racingMapper = spy(mapper);
        doAnswer(call -> {
            var count = mapper.selectCount(call.getArgument(0));
            assertEquals(0L, count);
            bothChecked.countDown();
            assertTrue(bothChecked.await(10, TimeUnit.SECONDS));
            return count;
        }).when(racingMapper).selectCount(any());
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.NONE);
        var coordinator = new JobTriggerSyncCoordinator(new JobTriggerSyncRepository(mapper),
                scheduler, manager, new JobTriggerSyncProperties());
        var service = new YcJobTriggerServiceImpl(racingMapper, scheduler, new ObjectMapper(), coordinator, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
        java.util.concurrent.Callable<EngineErrorCode> create = () -> {
            var dto = new YcJobTriggerDTO();
            dto.setJobKey("same-new-job");
            dto.setChainId(1L);
            dto.setCron("0 0 * * * *");
            dto.setProvider("none");
            try {
                new TransactionTemplate(manager).executeWithoutResult(status -> service.save(dto));
                return null;
            } catch (EnginePlatformException conflict) {
                return conflict.code();
            }
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(create);
            var second = workers.submit(create);
            var outcomes = java.util.Arrays.asList(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(java.util.Objects::isNull).count());
            assertEquals(1, outcomes.stream().filter(EngineErrorCode.CONCURRENT_MODIFICATION::equals).count());
        }
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM yc_job_trigger WHERE job_key='same-new-job'", Integer.class));
    }

    private static YcJobTriggerDTO localRename() {
        var dto = new YcJobTriggerDTO();
        dto.setId(7L);
        dto.setJobKey("renamed-local-job");
        dto.setChainId(1L);
        dto.setCron("0 30 * * * *");
        dto.setProvider("local");
        return dto;
    }

    private static java.util.Date oldUpdateTime() {
        // Bind through the same JDBC conversion as production; the server may use another zone.
        return new java.util.Date(System.currentTimeMillis() - 120_000);
    }

    private static JobTriggerSyncCoordinator coordinator(JobScheduler scheduler) {
        return new JobTriggerSyncCoordinator(new JobTriggerSyncRepository(mapper),
                scheduler, manager, new JobTriggerSyncProperties());
    }
}
