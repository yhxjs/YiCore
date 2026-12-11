/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.cluster.RegistryResourceType;
import com.yicore.engine.cluster.RegistrySyncAction;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.validate.IrPlatformValidationService;
import com.yicore.engine.validate.ValidationReceipt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class YcChainStrictPublishServiceTest {



    @Test
    void revalidatesBeforeChainLockSoCompileStaysOutOfTheLockWindow() {
        YcChainMapper chainMapper = mock(YcChainMapper.class);
        YcChainVersionMapper versionMapper = mock(YcChainVersionMapper.class);
        IrPlatformValidationService platformValidationService = mock(IrPlatformValidationService.class);
        YcChain chain = chain(12L, 1, "hash-1");
        YcChainVersion version = new YcChainVersion();
        version.setChainId(12L);
        version.setVersionNo(1);
        version.setCompiledHash("hash-1");
        version.setAction("SAVE_DRAFT");
        version.setIrJson(validIr());
        version.setValidateReportJson("{\"passed\":true,\"draftVersionNo\":1,\"compiledHash\":\"hash-1\"}");
        when(chainMapper.selectById(12L)).thenReturn(chain);
        when(chainMapper.selectByIdForUpdate(12L)).thenReturn(chain);
        when(versionMapper.selectExact(12L, 1)).thenReturn(version);
        when(platformValidationService.checkPublication(12L, 1, "hash-1"))
                .thenReturn(new ValidationReceipt(1, "hash-1", true, List.of(), Instant.now()));
        when(versionMapper.updatePublishAction(12L, 1, "hash-1")).thenReturn(1);
        when(chainMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);

        YcChainPublishServiceImpl service = new YcChainPublishServiceImpl(
                chainMapper, versionMapper, new ObjectMapper(),
                mock(RegistryClusterSyncPublisherPort.class), org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class));
        configure(service);
        service.setJdbcTemplate(jdbc);
        service.setPlatformValidationService(platformValidationService);

        service.publish(12L, 1, "hash-1");

        // 编译与全量校验在行锁外执行，避免并发发布占满连接池。
        InOrder order = inOrder(chainMapper, platformValidationService, versionMapper);
        order.verify(chainMapper).selectById(12L);
        order.verify(platformValidationService).checkPublication(12L, 1, "hash-1");
        order.verify(chainMapper).selectByIdForUpdate(12L);
        order.verify(versionMapper).updatePublishAction(12L, 1, "hash-1");
        ArgumentCaptor<UpdateWrapper> updateCaptor = ArgumentCaptor.forClass(UpdateWrapper.class);
        order.verify(chainMapper).update(isNull(), updateCaptor.capture());
        String sql = updateCaptor.getValue().getSqlSegment();
        assertTrue(sql.contains("version"));
        assertTrue(sql.contains("draft_version_no"));
        assertTrue(sql.contains("compiled_hash"));
    }

    @Test
    void movesPointerWithoutCopyingVersionAndPublishesRegistryEvent() {
        YcChainMapper chainMapper = mock(YcChainMapper.class);
        YcChainVersionMapper versionMapper = mock(YcChainVersionMapper.class);
        RegistryClusterSyncPublisherPort publisher = mock(RegistryClusterSyncPublisherPort.class);
        YcChain chain = chain(7L, 1, "hash-1");
        YcChainVersion version = new YcChainVersion();
        version.setChainId(7L);
        version.setVersionNo(1);
        version.setCompiledHash("hash-1");
        version.setAction("SAVE_DRAFT");
        version.setIrJson(validIr());
        version.setValidateReportJson("{\"passed\":true,\"draftVersionNo\":1,\"compiledHash\":\"hash-1\"}");
        when(chainMapper.selectById(7L)).thenReturn(chain);
        when(chainMapper.selectByIdForUpdate(7L)).thenReturn(chain);
        when(versionMapper.selectExact(7L, 1)).thenReturn(version);
        when(versionMapper.updatePublishAction(7L, 1, "hash-1")).thenReturn(1);
        when(chainMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);

        YcChainPublishServiceImpl service = new YcChainPublishServiceImpl(
                chainMapper, versionMapper, new ObjectMapper(), publisher,
                org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class));
        configure(service);
        service.setJdbcTemplate(jdbc);

        service.publish(7L, 1, "hash-1");

        verify(versionMapper, never()).insert(any(YcChainVersion.class));
        verify(versionMapper).updatePublishAction(7L, 1, "hash-1");
        verify(chainMapper).update(isNull(), any(UpdateWrapper.class));
        ArgumentCaptor<RegistrySyncEvent> eventCaptor = ArgumentCaptor.forClass(RegistrySyncEvent.class);
        verify(publisher).publishAfterCommit(eventCaptor.capture());
        RegistrySyncEvent event = eventCaptor.getValue();
        assertEquals(RegistryResourceType.CHAIN, event.resourceType());
        assertEquals(RegistrySyncAction.PUBLISH, event.action());
        assertEquals("orders", event.resourceCode());
        assertEquals("1", event.version());
        assertEquals("hash-1", event.hash());
        assertEquals(4L, event.governanceRevision());
    }

    @Test
    void rejectsStaleDraftHashBeforeWriting() {
        YcChainMapper chainMapper = mock(YcChainMapper.class);
        YcChain chain = chain(8L, 2, "new-hash");
        when(chainMapper.selectById(8L)).thenReturn(chain);
        YcChainPublishServiceImpl service = new YcChainPublishServiceImpl(
                chainMapper, mock(YcChainVersionMapper.class), new ObjectMapper(),
                mock(RegistryClusterSyncPublisherPort.class), org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class));
        configure(service);

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION,
                assertThrows(EnginePlatformException.class, () -> service.publish(8L, 1, "old-hash")).code());
        verify(chainMapper, never()).update(isNull(), any(UpdateWrapper.class));
    }

    private static void configure(YcChainPublishServiceImpl service) {
        var transactions = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        service.setTransactionManager(transactions);
        service.setDocumentAuthority(mock(com.yicore.engine.flow.FlowDocumentAuthority.class));
        service.setReleaseDependencies(mock(com.yicore.engine.runtime.registry.ReleaseDependencies.class), mock(com.yicore.runtime.compile.RuntimeCompiler.class));
        var packages = mock(com.yicore.engine.flow.FlowReleasePackageService.class);
        when(packages.create(anyLong(), anyInt(), anyString(), anyString())).thenReturn("d".repeat(64));
        service.setFlowReleasePackageService(packages);
        var validation = mock(IrPlatformValidationService.class);
        when(validation.checkPublication(anyLong(), anyInt(), anyString()))
                .thenAnswer(call -> new ValidationReceipt(call.getArgument(1), call.getArgument(2), true, List.of(), Instant.now()));
        service.setPlatformValidationService(validation);
    }

    private static String validIr() {
        return """
                {"schemaVersion":"1.1","chain":{"code":"orders","name":"Orders","version":"1","root":{"id":"root","type":"THEN","children":[]},"variables":[]},
                "limits":{"timeoutMs":1000,"maxIterations":10,"maxParallelism":1,"maxDepth":5,"maxNodeExecutions":100,"maxContextBytes":65536},
                "ui":{"positions":{"root":{"x":0,"y":0}},"viewport":{"x":0,"y":0,"zoom":1}}}
                """;
    }

    private static YcChain chain(long id, int draft, String hash) {
        YcChain chain = new YcChain();
        chain.setId(id);
        chain.setChainName("orders");
        chain.setDraftVersionNo(draft);
        chain.setCompiledHash(hash);
        chain.setVersion(4);
        chain.setRegistryRevision(3L);
        chain.setDelFlag("0");
        chain.setPublishStatus(ChainPublishStatus.READY_TO_PUBLISH);
        return chain;
    }




}
