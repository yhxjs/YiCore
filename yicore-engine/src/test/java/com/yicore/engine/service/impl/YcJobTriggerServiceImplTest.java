/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.JobScheduler;
import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.job.JobTriggerSyncCoordinator;
import com.yicore.engine.mapper.YcJobTriggerMapper;
import com.yicore.engine.mapper.YcChainMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class YcJobTriggerServiceImplTest {

    @Mock
    private YcJobTriggerMapper mapper;
    @Mock
    private JobScheduler jobScheduler;
    @Mock
    private JobTriggerSyncCoordinator coordinator;
    @Mock
    private YcChainMapper chainMapper;
    @Mock
    private JdbcTemplate jdbc;

    private YcJobTriggerServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(jobScheduler.provider()).thenReturn(JobProvider.LOCAL);
        lenient().when(chainMapper.selectById(12L)).thenReturn(publishedChain(12L, "demo"));
        lenient().when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(1);
        service = new YcJobTriggerServiceImpl(
                mapper, jobScheduler, new ObjectMapper(), coordinator, chainMapper, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
    }

    @Test
    void save_insertPersistsThenRequestsLocalSynchronization() {
        when(mapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(mapper.insert(any(YcJobTrigger.class))).thenAnswer(inv -> {
            YcJobTrigger e = inv.getArgument(0);
            e.setId(10L);
            return 1;
        });

        YcJobTriggerDTO dto = new YcJobTriggerDTO();
        dto.setJobKey("k1");
        dto.setChainId(12L);
        dto.setCron("0 * * * * *");
        dto.setProvider("local");

        Long id = service.save(dto);
        assertEquals(10L, id);

        ArgumentCaptor<YcJobTrigger> entityCap = ArgumentCaptor.forClass(YcJobTrigger.class);
        verify(mapper).insert(entityCap.capture());
        assertEquals(12L, entityCap.getValue().getChainId());
        assertEquals("demo", entityCap.getValue().getChainCode());
        assertEquals("PENDING", entityCap.getValue().getSyncStatus());
        assertEquals("local", entityCap.getValue().getProvider());

        InOrder order = inOrder(mapper, coordinator);
        order.verify(mapper).insert(any(YcJobTrigger.class));
        order.verify(coordinator).request(10L);
        verifyNoSchedulerEffects(jobScheduler);
    }

    @Test
    void save_requiresChain() {
        YcJobTriggerDTO dto = new YcJobTriggerDTO();
        dto.setJobKey("k");
        dto.setCron("0 * * * * *");
        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.save(dto));
        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
    }

    @Test
    void save_rejectsMissingChainIdBeforePersistence() {
        YcJobTriggerDTO dto = validDto("missing-id", "local");
        dto.setChainId(404L);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.save(dto));

        assertEquals(EngineErrorCode.RESOURCE_NOT_FOUND, failure.code());
        verifyNoInteractions(mapper, coordinator);
    }

    @Test
    void save_rejectsDeletedDisabledOrUnpublishedTargetsBeforePersistence() {
        for (String invalidState : new String[]{"deleted", "disabled", "unpublished"}) {
            YcChain chain = publishedChain(12L, "demo");
            switch (invalidState) {
                case "deleted" -> chain.setDelFlag("2");
                case "disabled" -> chain.setEnable(0);
                case "unpublished" -> chain.setPublishedVersionNo(null);
                default -> throw new AssertionError(invalidState);
            }
            lenient().when(chainMapper.selectById(12L)).thenReturn(chain);
            YcJobTriggerDTO dto = validDto("invalid-target", "local");
            dto.setChainId(12L);

            EnginePlatformException failure = assertThrows(
                    EnginePlatformException.class, () -> service.save(dto));

            assertEquals("deleted".equals(invalidState)
                    ? EngineErrorCode.RESOURCE_NOT_FOUND : EngineErrorCode.INVALID_REQUEST, failure.code());
        }
        verifyNoInteractions(mapper, coordinator);
    }

    @Test
    void save_acceptsPublishedChainIdWithNewerUnpublishedDraft() {
        YcChain chain = publishedChain(12L, "demo");
        chain.setPublishStatus("DIRTY");
        chain.setDraftVersionNo(2);
        lenient().when(chainMapper.selectById(12L)).thenReturn(chain);
        YcJobTriggerDTO dto = validDto("published-id", "local");
        dto.setChainId(12L);

        service.save(dto);

        verify(chainMapper).selectById(12L);
        verify(mapper).insert(any(YcJobTrigger.class));
        verify(coordinator).request(any());
    }

    @Test
    void save_defaultsProviderToConfiguredXxlScheduler() {
        when(jobScheduler.provider()).thenReturn(JobProvider.XXL);

        service.save(validDto("configured-provider", null));

        ArgumentCaptor<YcJobTrigger> saved = ArgumentCaptor.forClass(YcJobTrigger.class);
        verify(mapper).insert(saved.capture());
        assertEquals("xxl", saved.getValue().getProvider());
    }

    @Test
    void save_nonePersistsWithoutScheduling() {
        when(jobScheduler.provider()).thenReturn(JobProvider.NONE);
        when(mapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(mapper.insert(any(YcJobTrigger.class))).thenAnswer(inv -> {
            YcJobTrigger entity = inv.getArgument(0);
            entity.setId(11L);
            return 1;
        });
        YcJobTriggerDTO dto = validDto("none-job", "none");

        assertEquals(11L, service.save(dto));

        verify(coordinator).request(11L);
        verifyNoSchedulerEffects(jobScheduler);
    }

    @Test
    void save_rejectsUnknownProviderBeforePersistence() {
        YcJobTriggerDTO dto = validDto("bad-provider", "mystery");

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.save(dto));

        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        verifyNoInteractions(mapper);
    }

    @Test
    void save_rejectsProviderThatDoesNotMatchActiveScheduler() {
        YcJobTriggerDTO dto = validDto("xxl-on-local", "xxl");

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class, () -> service.save(dto));

        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        verifyNoInteractions(mapper);
    }

    @Test
    void save_rejectsMalformedOrNonObjectParamsBeforePersistence() {
        for (String params : new String[]{"{broken", "[1,2]", "\"text\""}) {
            YcJobTriggerDTO dto = validDto("bad-json", "local");
            dto.setParamsJson(params);

            EnginePlatformException failure = assertThrows(
                    EnginePlatformException.class, () -> service.save(dto));

            assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        }
        verifyNoInteractions(mapper);
    }

    @Test
    void pausePersistsThenRequestsSynchronization() {
        YcJobTrigger row = activeRow(5L, "pk");
        when(mapper.selectByIdForUpdate(5L)).thenReturn(row);
        when(mapper.updateById(any(YcJobTrigger.class))).thenReturn(1);

        service.pause(5L);

        ArgumentCaptor<YcJobTrigger> cap = ArgumentCaptor.forClass(YcJobTrigger.class);
        verify(mapper).updateById(cap.capture());
        assertEquals(1, cap.getValue().getPaused());
        InOrder order = inOrder(mapper, coordinator);
        order.verify(mapper).updateById(row);
        order.verify(coordinator).request(5L);
        verifyNoSchedulerEffects(jobScheduler);
    }

    @Test
    void resumePersistsThenRequestsSynchronization() {
        YcJobTrigger row = activeRow(6L, "resume-key");
        row.setPaused(1);
        when(mapper.selectByIdForUpdate(6L)).thenReturn(row);
        when(mapper.updateById(any(YcJobTrigger.class))).thenReturn(1);

        service.resume(6L);

        assertEquals(0, row.getPaused());
        InOrder order = inOrder(mapper, coordinator);
        order.verify(mapper).updateById(row);
        order.verify(coordinator).request(6L);
        verifyNoSchedulerEffects(jobScheduler);
    }

    @Test
    void deleteSoftDeletesBeforeRequestingSynchronization() {
        YcJobTrigger row = activeRow(7L, "dk");
        when(mapper.selectByIdForUpdate(7L)).thenReturn(row);
        when(mapper.updateById(any(YcJobTrigger.class))).thenReturn(1);

        service.delete(7L);

        InOrder order = inOrder(mapper, coordinator);
        order.verify(mapper).updateById(row);
        order.verify(coordinator).request(7L, "dk");
        ArgumentCaptor<YcJobTrigger> cap = ArgumentCaptor.forClass(YcJobTrigger.class);
        verify(mapper).updateById(cap.capture());
        assertEquals(1, cap.getValue().getDelFlag());
        verifyNoSchedulerEffects(jobScheduler);
    }

    @Test
    void deleteXxlPersistsPendingDesiredStateWithoutExternalCall() {
        JobScheduler aware = mock(JobScheduler.class);
        service = new YcJobTriggerServiceImpl(
                mapper, aware, new ObjectMapper(), coordinator, chainMapper, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
        YcJobTrigger row = activeRow(8L, "xxl-delete");
        row.setProvider("xxl");
        row.setXxlJobId(42L);
        when(mapper.selectByIdForUpdate(8L)).thenReturn(row);
        when(mapper.updateById(any(YcJobTrigger.class))).thenReturn(1);

        service.delete(8L);

        assertEquals(1, row.getDelFlag());
        assertEquals("PENDING", row.getSyncStatus());
        assertNull(row.getSyncMsg());
        verify(coordinator).request(8L);
        verifyNoSchedulerEffects(aware);
    }

    @Test
    void retrySyncLocalPersistsPendingAndRequestsSynchronization() {
        YcJobTrigger row = activeRow(1L, "lk");
        row.setProvider("local");
        when(mapper.selectByIdForUpdate(1L)).thenReturn(row);
        service.retrySync(1L);
        assertEquals("PENDING", row.getSyncStatus());
        verify(coordinator).request(1L);
    }

    @Test
    void invalidLocalCronOrZoneIsRejectedBeforeCreatingOrUpdatingRows() {
        for (Long id : new Long[]{null, 1L}) {
            for (boolean invalidCron : new boolean[]{false, true}) {
                var dto = validDto("invalid-job", "local");
                dto.setId(id);
                if (invalidCron) {
                    dto.setCron("not-a-cron");
                } else {
                    dto.setZoneId("Not/A_Timezone");
                }
                var failure = assertThrows(EnginePlatformException.class, () -> service.save(dto));
                assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
            }
        }
        verifyNoInteractions(mapper, coordinator);
    }

    @Test
    void concurrentJobKeyInsertConflictBecomesDomainConflict() {
        when(mapper.insert(any(YcJobTrigger.class))).thenThrow(new DuplicateKeyException(
                "Duplicate entry 'same-name' for key 'yc_job_trigger.uk_job_key'"));

        var failure = assertThrows(EnginePlatformException.class,
                () -> service.save(validDto("same-name", "local")));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
        verifyNoInteractions(coordinator);
    }

    @Test
    void concurrentJobKeyRenameConflictBecomesDomainConflict() {
        var row = activeRow(1L, "original");
        when(mapper.selectByIdForUpdate(1L)).thenReturn(row);
        when(mapper.updateById(any(YcJobTrigger.class))).thenThrow(new DuplicateKeyException(
                "Duplicate entry 'same-name' for key 'uk_job_key'"));
        var dto = validDto("same-name", "local");
        dto.setId(1L);

        var failure = assertThrows(EnginePlatformException.class, () -> service.save(dto));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
        verifyNoInteractions(coordinator);
    }

    @Test
    void unrelatedUniqueConstraintFailureRemainsAnInternalFailure() {
        var duplicate = new DuplicateKeyException("Duplicate entry '1' for key 'PRIMARY'");
        when(mapper.insert(any(YcJobTrigger.class))).thenThrow(duplicate);

        assertSame(duplicate, assertThrows(DuplicateKeyException.class,
                () -> service.save(validDto("same-name", "local"))));
        verifyNoInteractions(coordinator);
    }

    @Test
    void saveXxlPersistsPendingWithoutCallingExternalScheduler() {
        JobScheduler aware = mock(JobScheduler.class);
        when(aware.provider()).thenReturn(JobProvider.XXL);
        service = new YcJobTriggerServiceImpl(
                mapper, aware, new ObjectMapper(), coordinator, chainMapper, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);

        when(mapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(mapper.insert(any(YcJobTrigger.class))).thenAnswer(inv -> {
            YcJobTrigger e = inv.getArgument(0);
            e.setId(20L);
            return 1;
        });
        YcJobTriggerDTO dto = new YcJobTriggerDTO();
        dto.setJobKey("xxl-k");
        dto.setChainId(12L);
        dto.setCron("0 0 * * * ?");
        dto.setProvider("xxl");

        service.save(dto);

        ArgumentCaptor<YcJobTrigger> cap = ArgumentCaptor.forClass(YcJobTrigger.class);
        verify(mapper).insert(cap.capture());
        assertEquals("PENDING", cap.getValue().getSyncStatus());
        assertNull(cap.getValue().getXxlJobId());
        verify(coordinator).request(20L);
        verifyNoSchedulerEffects(aware);
    }

    @Test
    void updateXxlClearsFailureAndPersistsPendingBeforeRequest() {
        JobScheduler aware = mock(JobScheduler.class);
        when(aware.provider()).thenReturn(JobProvider.XXL);
        service = new YcJobTriggerServiceImpl(
                mapper, aware, new ObjectMapper(), coordinator, chainMapper, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);
        YcJobTrigger row = activeRow(21L, "xxl-update");
        row.setProvider("xxl");
        row.setSyncStatus("FAILED");
        row.setSyncMsg("admin down");
        when(mapper.selectByIdForUpdate(21L)).thenReturn(row);
        when(mapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(mapper.updateById(row)).thenReturn(1);
        YcJobTriggerDTO dto = validDto("xxl-update", "xxl");
        dto.setId(21L);

        Long id = service.save(dto);
        assertEquals(21L, id);

        assertEquals("PENDING", row.getSyncStatus());
        assertNull(row.getSyncMsg());
        InOrder order = inOrder(mapper, coordinator);
        order.verify(mapper).updateById(row);
        order.verify(coordinator).request(21L);
        verifyNoSchedulerEffects(aware);
    }

    @Test
    void retrySyncXxlPersistsPendingBeforeRequest() {
        JobScheduler aware = mock(JobScheduler.class);
        service = new YcJobTriggerServiceImpl(
                mapper, aware, new ObjectMapper(), coordinator, chainMapper, com.yicore.engine.security.ResourceAccessTestSupport.allowAll(), jdbc);

        YcJobTrigger row = activeRow(3L, "rk");
        row.setProvider("xxl");
        row.setXxlJobId(9L);
        row.setSyncStatus("FAILED");
        row.setSyncMsg("admin down");
        when(mapper.selectByIdForUpdate(3L)).thenReturn(row);
        when(mapper.updateById(row)).thenReturn(1);

        service.retrySync(3L);

        assertEquals("PENDING", row.getSyncStatus());
        assertNull(row.getSyncMsg());
        InOrder order = inOrder(mapper, coordinator);
        order.verify(mapper).updateById(row);
        order.verify(coordinator).request(3L);
        verifyNoSchedulerEffects(aware);
    }

    @Test
    void toSpec_mapsPausedAndXxlId() {
        YcJobTrigger row = activeRow(1L, "t");
        row.setPaused(1);
        row.setCron("0 0 * * * *");
        row.setZoneId("UTC");
        row.setXxlJobId(5L);
        JobTriggerSpec spec = YcJobTriggerServiceImpl.toSpec(row);
        assertTrue(spec.isPaused());
        assertEquals("t", spec.getJobKey());
        assertEquals("UTC", spec.getZoneId());
        assertEquals(5L, spec.getXxlJobId());
    }

    private static YcJobTrigger activeRow(Long id, String key) {
        YcJobTrigger row = new YcJobTrigger();
        row.setId(id);
        row.setJobKey(key);
        row.setChainId(12L);
        row.setChainCode("c");
        row.setCron("0 * * * * *");
        row.setZoneId("Asia/Shanghai");
        row.setPaused(0);
        row.setProvider("local");
        row.setDelFlag(0);
        row.setSyncStatus("NONE");
        return row;
    }

    private static YcChain publishedChain(Long id, String code) {
        YcChain chain = new YcChain();
        chain.setId(id);
        chain.setChainName(code);
        chain.setDelFlag("0");
        chain.setEnable(1);
        chain.setPublishedVersionNo(1);
        return chain;
    }

    private static YcJobTriggerDTO validDto(String jobKey, String provider) {
        YcJobTriggerDTO dto = new YcJobTriggerDTO();
        dto.setJobKey(jobKey);
        dto.setChainId(12L);
        dto.setCron("0 * * * * *");
        dto.setProvider(provider);
        dto.setParamsJson("{}");
        return dto;
    }

    private static void verifyNoSchedulerEffects(JobScheduler scheduler) {
        verify(scheduler, never()).schedule(any());
        verify(scheduler, never()).update(any());
        verify(scheduler, never()).pause(anyString());
        verify(scheduler, never()).resume(anyString());
        verify(scheduler, never()).remove(any(JobTriggerSpec.class));
    }
}
