/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.contract.InputContractValidator;
import com.yicore.engine.contract.OutputContractProjector;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.registry.InMemoryScriptSourceRegistry;
import com.yicore.engine.runtime.registry.RegistryIdentity;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.service.impl.YcExecuteServiceImpl;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.registry.InMemoryChainRegistry;
import java.time.Clock;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import com.yicore.engine.trace.ExecutionFinalizationJournal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class YcExecuteServiceTest {
    @TempDir
    Path journalDirectory;

    @Test
    void executesThePinnedRuntimeSnapshot() throws Exception {
        MutableComponentRegistry components = new MutableComponentRegistry();
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                components, (chainCode, version) -> null);
        CompiledChain compiled = compiler.compile(new ChainDefinition(
                "orders", "Orders", "5", emptyThen(), List.of()));
        TreeChainRuntime runtime = new TreeChainRuntime(
                compiler, components, () -> "runtime-generated-id-must-not-be-used");
        InMemoryScriptSourceRegistry scripts = new InMemoryScriptSourceRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());
        RegistryIdentity identity = new RegistryIdentity(
                "orders", "5", compiled.semanticHash(), 3L);
        coordinator.replace(new RuntimeRegistryCoordinator.Candidate(
                Map.of("orders", compiled), Map.of("orders@5", compiled), Map.of(),
                Map.of("orders", identity), Map.of("orders@5", identity),
                Map.of(com.yicore.engine.runtime.registry.PublishedReferenceClosure.environmentKey("development", "orders"), identity)));

        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        when(steps.insertBySequenceIfAbsent(any(YcExecStep.class))).thenReturn(1);
        ObjectMapper json = new ObjectMapper();
        PublishedChainExecutionFacade facade = new DefaultPublishedChainExecutionFacade(
                coordinator, runtime, chains, logs, new DatabaseTraceSink(steps, json, new TraceWorkspaceProperties()),
                new InputContractValidator(json), new OutputContractProjector(), json,
                new ExecutionFinalizationQueue(10, 3, command -> true, Clock.systemUTC(),
                        new ExecutionFinalizationJournal(journalDirectory)));
        ((DefaultPublishedChainExecutionFacade) facade).setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        ((DefaultPublishedChainExecutionFacade) facade).setReleases(org.mockito.Mockito.mock(com.yicore.engine.runtime.registry.ReleaseDependencies.class));
        YcExecuteServiceImpl service = new YcExecuteServiceImpl(facade);
        String requestedTraceId = "0123456789abcdef0123456789abcdef";
        YcDebugRequest request = new ObjectMapper()
                .readValue("{\"chainName\":\"orders\",\"params\":{},\"traceId\":\""
                        + requestedTraceId + "\"}", YcDebugRequest.class);

        var result = service.debug(request);

        assertTrue(result.getSuccess());
        assertEquals(requestedTraceId, result.getTraceId());
        assertEquals("orders", result.getChainCode());
        assertEquals("5", result.getChainVersion());
        assertEquals(compiled.semanticHash(), result.getCompiledHash());
        assertEquals("COMPLETE", result.getTraceStatus());
        assertTrue(result.getLastEventSequence() >= 2);
        // 会话按批落库：终态 flush 时一次 multi-row INSERT 携带全部事件
    verify(steps, atLeastOnce()).insertBatchBySequenceIfAbsent(
            org.mockito.ArgumentMatchers.argThat(
                    (java.util.List<com.yicore.engine.domain.po.YcExecStep> batch) ->
                            batch != null && batch.size() >= 2));
    }

    private static NodeDefinition emptyThen() {
        return new NodeDefinition(
                "root", NodeType.THEN, null, List.of(), null, null, null, null,
                Map.of(), null, null, null, List.of(), null, null, Map.of(),
                null, null, null, null, null, null, null,
                Map.of(), Map.of(), null, null, null, null, Map.of(), null);
    }

    private static YcChain metadata() {
        YcChain chain = new YcChain();
        chain.setId(1L);
        chain.setChainName("orders");
        chain.setEnable(1);
        chain.setPublishedVersionNo(5);
        chain.setDelFlag("0");
        return chain;
    }

    private final YcExecuteServiceImpl service = new YcExecuteServiceImpl((code, input, options) ->
            new YcExecuteResult("trace", 1L, "FAILED", false, 1L, "chain failed", Map.of(),
                    List.of(), code, "1", "hash", "COMPLETE", 2L));

    @Test
    void debugReturnsFailedChainResult() {
        assertFalse(service.debug(request()).getSuccess());
    }

    @Test
    void executePropagatesChainFailureByDefaultAndWhenExplicitlyFalse() {
        assertEquals(EngineErrorCode.VALIDATION_FAILED,
                assertThrows(EnginePlatformException.class, () -> service.execute(request())).code());
        for (Boolean returnFailure : new Boolean[]{null, false}) {
            YcExecuteOptions options = new YcExecuteOptions();
            options.setReturnFailureVo(returnFailure);
            assertEquals(EngineErrorCode.VALIDATION_FAILED,
                    assertThrows(EnginePlatformException.class, () -> service.execute(request(), options)).code());
        }
    }

    @Test
    void executeReturnsFailedChainResultWhenRequested() {
        YcExecuteOptions options = new YcExecuteOptions();
        options.setReturnFailureVo(true);

        assertFalse(service.execute(request(), options).getSuccess());
    }

    @Test
    void debugAndFailureVoOptionsStillRejectMissingEntryParameters() {
        YcExecuteOptions options = new YcExecuteOptions();
        options.setReturnFailureVo(true);

        assertEquals(EngineErrorCode.INVALID_REQUEST,
                assertThrows(EnginePlatformException.class, () -> service.debug(null)).code());
        assertEquals(EngineErrorCode.INVALID_REQUEST,
                assertThrows(EnginePlatformException.class, () -> service.execute(null, options)).code());
    }

    private static YcDebugRequest request() {
        YcDebugRequest request = new YcDebugRequest();
        request.setChainName("orders");
        return request;
    }
}
