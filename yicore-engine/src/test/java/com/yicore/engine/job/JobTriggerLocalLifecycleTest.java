/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobScheduler;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.LocalCronJobScheduler;
import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcJobTriggerMapper;
import com.yicore.engine.service.YcJobTriggerService;
import com.yicore.engine.service.impl.YcJobTriggerServiceImpl;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class JobTriggerLocalLifecycleTest {
    @BeforeAll
    static void initializeMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), YcJobTrigger.class);
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void deletionCancelsOriginalPlanOnlyAfterCommit() {
        var row = row();
        var mapper = mapper(row);
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            var service = service(mapper, scheduler);
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(row));
            TransactionSynchronizationManager.initSynchronization();
            service.delete(row.getId());
            assertTrue(scheduler.isScheduled("original"));
            commitCallbacks();
            assertFalse(scheduler.isScheduled("original"));
            assertEquals(0, scheduler.size());
        }
    }

    @Test
    void renameReplacesPlanAndOldNameCanBeReused() {
        var row = row();
        var mapper = mapper(row);
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            var service = service(mapper, scheduler);
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(row));
            var dto = new YcJobTriggerDTO();
            dto.setId(row.getId());
            dto.setJobKey("renamed");
            dto.setChainId(1L);
            dto.setCron(row.getCron());
            dto.setProvider("local");
            service.save(dto);
            assertFalse(scheduler.isScheduled("original"));
            assertTrue(scheduler.isScheduled("renamed"));
            assertEquals(1, scheduler.size());
            var replacement = row();
            replacement.setId(8L);
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(replacement));
            assertTrue(scheduler.isScheduled("original"));
            assertEquals(2, scheduler.size());
        }
    }

    @Test
    void rollbackKeepsTheOriginalPlan() {
        var row = row();
        var mapper = mapper(row);
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            var service = service(mapper, scheduler);
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(row));
            TransactionSynchronizationManager.initSynchronization();
            service.delete(row.getId());
            for (var callback : TransactionSynchronizationManager.getSynchronizations()) {
                callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            assertTrue(scheduler.isScheduled("original"));
            assertEquals(1, scheduler.size());
        }
    }

    @Test
    void delayedDeleteCallbackDoesNotCancelAReusedName() {
        var deleted = row();
        var mapper = mapper(deleted);
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            var service = service(mapper, scheduler);
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(deleted));
            TransactionSynchronizationManager.initSynchronization();
            service.delete(deleted.getId());
            var replacement = row();
            replacement.setId(8L);
            when(mapper.selectOne(any())).thenReturn(replacement);
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(replacement));
            commitCallbacks();
            assertTrue(scheduler.isScheduled("original"));
            assertEquals(1, scheduler.size());
        }
    }

    private static YcJobTrigger row() {
        var row = new YcJobTrigger();
        row.setId(7L);
        row.setJobKey("original");
        row.setChainId(1L);
        row.setChainCode("audit");
        row.setCron("0 0 0 1 1 *");
        row.setZoneId("UTC");
        row.setParamsJson("{}");
        row.setProvider("local");
        row.setPaused(0);
        row.setDelFlag(0);
        row.setSyncStatus("PENDING");
        return row;
    }

    private static YcJobTriggerMapper mapper(YcJobTrigger row) {
        var mapper = mock(YcJobTriggerMapper.class);
        when(mapper.selectById(7L)).thenReturn(row);
        when(mapper.selectByIdForUpdate(7L)).thenReturn(row);
        return mapper;
    }

    private static YcJobTriggerServiceImpl service(YcJobTriggerMapper mapper, LocalCronJobScheduler scheduler) {
        var coordinator = coordinator(new JobTriggerSyncRepository(mapper), scheduler);
        var chains = mock(YcChainMapper.class);
        var chain = new YcChain();
        chain.setId(1L);
        chain.setChainName("audit");
        chain.setEnable(1);
        chain.setPublishedVersionNo(1);
        chain.setDelFlag("0");
        when(chains.selectById(1L)).thenReturn(chain);
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(any(), eq(Integer.class), any(), any())).thenReturn(1);
        return new YcJobTriggerServiceImpl(mapper, scheduler, new ObjectMapper(), coordinator, chains, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
    }

    private static void commitCallbacks() {
        for (var callback : TransactionSynchronizationManager.getSynchronizations()) {
            callback.afterCommit();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"pause", "delete", "rename"})
    void startupAppliesCurrentStateInsteadOfDetachedListSnapshot(String mutation) {
        var persisted = row();
        var stale = row();
        var mapper = mock(YcJobTriggerMapper.class);
        when(mapper.selectByIdForUpdate(7L)).thenReturn(persisted);
        var service = mock(YcJobTriggerService.class);
        when(service.listActiveForSchedule()).thenAnswer(call -> {
            switch (mutation) {
                case "pause" -> persisted.setPaused(1);
                case "delete" -> persisted.setDelFlag(1);
                case "rename" -> persisted.setJobKey("new-name");
                default -> throw new AssertionError(mutation);
            }
            return List.of(stale);
        });
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            var loader = new JobTriggerStartupLoader(service, scheduler,
                    coordinator(new JobTriggerSyncRepository(mapper), scheduler));
            loader.run(null);

            assertTrue(loader.isLocalReady());
            assertFalse(scheduler.isScheduled("original"));
            assertEquals("rename".equals(mutation), scheduler.isScheduled("new-name"));
        }
    }

    @Test
    void invalidRenameKeepsPersistedIdentityAndExistingPlan() {
        var row = row();
        var mapper = mock(YcJobTriggerMapper.class);
        when(mapper.selectByIdForUpdate(7L)).thenReturn(row);
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(row));
            var coordinator = coordinator(new JobTriggerSyncRepository(mapper), scheduler);
            var service = new YcJobTriggerServiceImpl(
                    mapper, scheduler, new ObjectMapper(), coordinator, mock(YcChainMapper.class), com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), mock(JdbcTemplate.class));
            var dto = new com.yicore.engine.domain.dto.YcJobTriggerDTO();
            dto.setId(7L);
            dto.setJobKey("new-name");
            dto.setChainId(1L);
            dto.setCron("not-a-cron");
            dto.setProvider("local");

            assertThrows(com.yicore.engine.exception.EnginePlatformException.class, () -> service.save(dto));

            assertEquals("original", row.getJobKey());
            assertTrue(scheduler.isScheduled("original"));
            assertFalse(scheduler.isScheduled("new-name"));
            verify(mapper, never()).updateById(any(YcJobTrigger.class));
        }
    }

    @Test
    void localSchedulingFailureIsPersistedAndSuccessfulRetryClearsIt() {
        var row = row();
        var mapper = mock(YcJobTriggerMapper.class);
        when(mapper.selectByIdForUpdate(7L)).thenReturn(row);
        var scheduler = mock(JobScheduler.class);
        when(scheduler.provider()).thenReturn(JobProvider.LOCAL);
        when(scheduler.update(any(JobTriggerSpec.class)))
                .thenThrow(new IllegalStateException("temporarily unavailable"))
                .thenReturn(com.yicore.common.job.JobSyncResult.synced(null));
        var coordinator = coordinator(new JobTriggerSyncRepository(mapper), scheduler);

        coordinator.synchronizeNow(7L);
        coordinator.synchronizeNow(7L);

        var writes = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper, times(2)).update(isNull(), writes.capture());
        assertTrue(writes.getAllValues().get(0).getParamNameValuePairs().containsValue("FAILED"));
        assertTrue(writes.getAllValues().get(0).getParamNameValuePairs().containsValue("temporarily unavailable"));
        assertTrue(writes.getAllValues().get(1).getParamNameValuePairs().containsValue("SYNCED"));
        verify(scheduler, times(2)).update(any(JobTriggerSpec.class));
    }

    @Test
    void committedRenameRetainsOldIdentityWhenTheFirstDatabaseReadFails() {
        var row = row();
        var repository = mock(JobTriggerSyncRepository.class);
        when(repository.findByIdForUpdate(7L))
                .thenThrow(new IllegalStateException("database temporarily unavailable")).thenReturn(row);
        try (var scheduler = new LocalCronJobScheduler(spec -> {})) {
            scheduler.schedule(YcJobTriggerServiceImpl.toSpec(row));
            row.setJobKey("new-name");
            var coordinator = coordinator(repository, scheduler);

            assertThrows(IllegalStateException.class, () -> coordinator.request(7L, "original"));
            coordinator.synchronizeNow(7L);

            assertFalse(scheduler.isScheduled("original"));
            assertTrue(scheduler.isScheduled("new-name"));
            assertEquals(1, scheduler.size());
        }
    }

    static JobTriggerSyncCoordinator coordinator(JobTriggerSyncRepository repository, JobScheduler scheduler) {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new JobTriggerSyncCoordinator(repository, scheduler, manager, new JobTriggerSyncProperties());
    }
}
