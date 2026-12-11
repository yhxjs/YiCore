/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import com.yicore.engine.version.ChainPublishStatus;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.ComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.ir.IrDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IrPlatformValidationServiceTest {

    @BeforeAll
    static void initializeLambdaQueryMetadata() {
        org.apache.ibatis.builder.MapperBuilderAssistant assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new com.baomidou.mybatisplus.core.MybatisConfiguration(), "validation-test");
        for (Class<?> entity : List.of(YcScript.class, YcScriptVersion.class, YcChain.class, YcChainVersion.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, entity);
        }
    }

    @Mock
    private YcChainMapper chainMapper;
    @Mock
    private YcChainVersionMapper versionMapper;
    @Mock
    private YcScriptMapper scriptMapper;
    @Mock
    private YcScriptVersionMapper scriptVersionMapper;
    @Mock
    private ComponentRegistry componentRegistry;
    @Mock
    private RuntimeCompiler runtimeCompiler;
    @Mock
    private ActionRegistry actionRegistry;

    private IrPlatformValidationServiceImpl service;
    private IrReferenceValidationService references;

    @BeforeEach
    void setUp() {
        references = new IrReferenceValidationService(
                scriptMapper, scriptVersionMapper, componentRegistry, actionRegistry);
        service = new IrPlatformValidationServiceImpl(
                chainMapper, versionMapper, references,
                runtimeCompiler, new ObjectMapper(), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContext.clear();
    }

    @Test
    void storedIrCannotValidateDependenciesWithoutAuthorization() {
        var access = org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class);
        org.mockito.Mockito.doThrow(new com.yicore.common.exception.BizException(403, "禁止访问依赖"))
                .when(access).requireDraft(any());
        service = new IrPlatformValidationServiceImpl(chainMapper, versionMapper, references,
                runtimeCompiler, new ObjectMapper(), access);
        when(chainMapper.selectById(9L)).thenReturn(chain(9L, 1, "hash-1", null));
        when(versionMapper.selectExact(9L, 1)).thenReturn(version(9L, 1, "hash-1"));
        assertEquals(403, assertThrows(com.yicore.common.exception.BizException.class,
                () -> service.validate(9L, 1, "hash-1", "alice")).getCode());
        org.mockito.Mockito.verifyNoInteractions(runtimeCompiler, componentRegistry);
        verify(versionMapper, never()).updateValidationReceipt(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsStaleRequestBeforeValidationAndDoesNotWriteReceipt() {
        YcChain chain = chain(7L, 3, "hash-new", null);
        when(chainMapper.selectById(7L)).thenReturn(chain);

        EnginePlatformException error = assertThrows(EnginePlatformException.class,
                () -> service.validate(7L, 2, "hash-old", "alice"));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, error.code());
        verify(versionMapper, never()).updateValidationReceipt(any(), any(), any(), any(), any());
    }

    @Test
    void publishedVersionIsReadOnlyAndCannotReceiveReceipt() {
        YcChain chain = chain(8L, 4, "hash-4", 4);
        when(chainMapper.selectById(8L)).thenReturn(chain);

        EnginePlatformException error = assertThrows(EnginePlatformException.class,
                () -> service.validate(8L, 4, "hash-4", "alice"));

        assertEquals(EngineErrorCode.VALIDATION_FAILED, error.code());
        verify(versionMapper, never()).updateValidationReceipt(any(), any(), any(), any(), any());
    }

    @Test
    void validatesImmutableIrAndWritesHashBoundReceiptAndStatus() {
        YcChain chain = chain(9L, 1, "hash-1", null);
        YcChainVersion version = version(9L, 1, "hash-1");
        when(chainMapper.selectById(9L)).thenReturn(chain);
        when(chainMapper.selectByIdForUpdate(9L)).thenReturn(chain);
        when(versionMapper.selectExact(9L, 1)).thenReturn(version);
        when(componentRegistry.find("noop")).thenReturn(Optional.of(org.mockito.Mockito.mock(RuntimeComponent.class)));
        when(runtimeCompiler.compile(any(com.yicore.runtime.ir.IrDocument.class)))
                .thenReturn(new CompiledChain("orders", "Orders", "1", null, List.of(),
                        ExecutionLimits.defaults(), "hash-1"));
        when(versionMapper.updateValidationReceipt(any(), any(), any(), any(), any())).thenReturn(1);
        when(chainMapper.updateValidationStatus(any(), any(), any(), any(), any())).thenReturn(1);

        ValidationReceipt receipt = service.validate(9L, 1, "hash-1", "alice");

        assertTrue(receipt.success());
        assertEquals(1, receipt.versionNo());
        assertEquals("hash-1", receipt.compiledHash());
        ArgumentCaptor<String> report = ArgumentCaptor.forClass(String.class);
        verify(versionMapper).updateValidationReceipt(eq(9L), eq(1), eq("hash-1"), report.capture(), eq("alice"));
        assertTrue(report.getValue().contains("\"passed\":true"));
        verify(chainMapper).updateValidationStatus(eq(9L), eq(1), eq("hash-1"), eq("READY_TO_PUBLISH"), eq("alice"));
    }

    @Test
    void actorDoesNotGrantPermissionWithoutSecurityContext() {
        SecurityContext.clear();
        YcChain chain = chain(11L, 1, "hash-1", null);
        YcChainVersion version = version(11L, 1, "hash-1");
        version.setIrJson(version.getIrJson().replace("\"config\":{}", "\"config\":{\"permission\":\"orders.read\"}"));
        when(chainMapper.selectById(11L)).thenReturn(chain);
        when(chainMapper.selectByIdForUpdate(11L)).thenReturn(chain);
        when(versionMapper.selectExact(11L, 1)).thenReturn(version);
        when(componentRegistry.find("noop")).thenReturn(Optional.of(org.mockito.Mockito.mock(RuntimeComponent.class)));
        when(runtimeCompiler.compile(any(com.yicore.runtime.ir.IrDocument.class)))
                .thenReturn(new CompiledChain("orders", "Orders", "1", null, List.of(),
                        ExecutionLimits.defaults(), "hash-1"));
        when(versionMapper.updateValidationReceipt(any(), any(), any(), any(), any())).thenReturn(1);
        when(chainMapper.updateValidationStatus(any(), any(), any(), any(), any())).thenReturn(1);

        ValidationReceipt receipt = service.validate(11L, 1, "hash-1", "alice");

        assertFalse(receipt.success());
        assertTrue(receipt.issues().stream().anyMatch(issue -> "PERMISSION_REQUIRED".equals(issue.getCode())));
    }

    @Test
    void discardsReportWhenDraftChangesDuringValidation() {
        YcChain initial = chain(10L, 1, "hash-1", null);
        YcChain changed = chain(10L, 2, "hash-2", null);
        when(chainMapper.selectById(10L)).thenReturn(initial);
        when(chainMapper.selectByIdForUpdate(10L)).thenReturn(changed);
        when(versionMapper.selectExact(10L, 1)).thenReturn(version(10L, 1, "hash-1"));
        when(componentRegistry.find("noop")).thenReturn(Optional.of(org.mockito.Mockito.mock(RuntimeComponent.class)));
        when(runtimeCompiler.compile(any(com.yicore.runtime.ir.IrDocument.class)))
                .thenReturn(new CompiledChain("orders", "Orders", "1", null, List.of(),
                        ExecutionLimits.defaults(), "hash-1"));

        EnginePlatformException error = assertThrows(EnginePlatformException.class,
                () -> service.validate(10L, 1, "hash-1", "alice"));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, error.code());
        verify(chainMapper).selectByIdForUpdate(10L);
        verify(versionMapper, never()).updateValidationReceipt(any(), any(), any(), any(), any());
        verify(chainMapper, never()).updateValidationStatus(any(), any(), any(), any(), any());
    }



    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void checksImmutableScriptVersionsInsideNestedLoop(boolean versionsExist) {
        YcScript script = new YcScript();
        script.setId(30L);
        script.setScriptCode("risk");
        script.setDelFlag("0");
        script.setEnable(1);
        script.setPublishedVersionNo(3);
        script.setPublishStatus(ChainPublishStatus.PUBLISHED);
        when(scriptMapper.selectList(any())).thenReturn(List.of(script));
        YcScriptVersion source = new YcScriptVersion();
        source.setScriptId(30L);
        source.setVersionNo(3);
        when(scriptVersionMapper.selectList(any()))
                .thenReturn(versionsExist ? List.of(source) : List.of());

        String root = """
                {"id":"root","type":"FOR","times":1,"body":{
                  "id":"body","type":"THEN","children":[
                    {"id":"script-node","type":"SCRIPT","language":"groovy",
                     "scriptRef":{"scriptCode":"risk","version":"3","functionLibraryVersion":"none"}}
                  ]}}
                """;
        String json = version(9L, 1, "hash-1").getIrJson().replace(
                "{\"id\":\"root\",\"type\":\"COMPONENT\",\"component\":\"noop\",\"config\":{},\"extensions\":{}}",
                root).replace("\"positions\":{\"root\":{\"x\":0,\"y\":0}}", """
                "positions":{"root":{"x":0,"y":0},"body":{"x":0,"y":0},
                             "script-node":{"x":0,"y":0}}
                """.trim());
        IrDocument document = IrCodec.shared().decode(json);
        List<ValidateIssue> issues = new ArrayList<>();

        references.validate(document, issues);

        if (versionsExist) {
            assertTrue(issues.isEmpty(), () -> "issues: " + issues);
            verify(scriptVersionMapper, never()).selectOne(any());
        } else {
            assertEquals(List.of("SCRIPT_VERSION_MISSING"),
                    issues.stream().map(ValidateIssue::getCode).toList());
            assertEquals(List.of("script-node"),
                    issues.stream().map(ValidateIssue::getNodeId).toList());
        }
    }

    private static YcChainVersion version(Long chainId, int versionNo, String compiledHash) {
        YcChainVersion version = new YcChainVersion();
        version.setChainId(chainId);
        version.setVersionNo(versionNo);
        version.setCompiledHash(compiledHash);
        version.setIrJson("{\"schemaVersion\":\"1.1\",\"chain\":{\"code\":\"orders\",\"name\":\"Orders\",\"version\":\"1\",\"root\":{\"id\":\"root\",\"type\":\"COMPONENT\",\"component\":\"noop\",\"config\":{},\"extensions\":{}},\"variables\":[]},\"limits\":{\"timeoutMs\":30000,\"maxIterations\":1000,\"maxParallelism\":16,\"maxDepth\":32,\"maxNodeExecutions\":10000,\"maxContextBytes\":10485760},\"ui\":{\"positions\":{\"root\":{\"x\":0,\"y\":0}},\"notes\":{},\"collapsedNodeIds\":[],\"viewport\":{\"x\":0,\"y\":0,\"zoom\":1}}}");
        return version;
    }

    private static YcChain chain(Long id, int draftVersion, String hash, Integer published) {
        YcChain chain = new YcChain();
        chain.setId(id);
        chain.setChainName("orders");
        chain.setDraftVersionNo(draftVersion);
        chain.setCompiledHash(hash);
        chain.setPublishedVersionNo(published);
        chain.setDelFlag("0");
        return chain;
    }
}
