/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.engine.contract.InputContractValidator;
import com.yicore.engine.contract.OutputContractProjector;
import com.yicore.engine.controller.YcExecuteController;
import com.yicore.engine.controller.YcWebhookController;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.vo.YcBizExecuteResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.job.AsyncExecutionJobService;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;
import com.yicore.engine.job.ChainJobHandler;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.registry.RegistryIdentity;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.runtime.registry.RuntimeRegistryLease;
import com.yicore.engine.service.YcExecuteService;
import com.yicore.engine.service.impl.YcBizExecuteServiceImpl;
import com.yicore.engine.service.impl.YcExecuteServiceImpl;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UnifiedExecutionEntryPointsTest {

    @Test
    void fourEntryPointsRouteThroughTheSamePublishedFacade() {
        AtomicInteger executions = new AtomicInteger();
        PublishedChainExecutionFacade facade = (chainCode, input, options) -> {
            int invocation = executions.incrementAndGet();
            String traceId = options != null && options.getPreassignedTraceId() != null
                    ? options.getPreassignedTraceId() : "trace-" + invocation;
            Long execId = options == null ? null : options.getPreassignedExecId();
            return new YcExecuteResult(
                    traceId, execId, "SUCCEEDED", true, 5L, "ok", Map.of("ok", true),
                    List.of(), chainCode, "7", "hash-v7", "COMPLETE", 14L);
        };
        YcExecuteService executeService = new YcExecuteServiceImpl(facade);
        EncryptedWebhookCallbackDispatcher dispatcher =
                (source, context, callbackPath, payload, execId) -> { };
        YcBizExecuteServiceImpl bizService = new YcBizExecuteServiceImpl(
                executeService,
                new InMemoryYcIdempotencyStore(),
                dispatcher,
                new ExecutionProperties(),
                mock(AsyncExecutionJobService.class));
        bizService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcExecuteController http = new YcExecuteController(executeService, org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class));
        YcWebhookController webhook = new YcWebhookController(bizService);
        var admission = mock(com.yicore.engine.security.ExecutionAdmission.class);
        when(admission.scheduled(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            JobTriggerSpec spec = call.getArgument(0);
            var saved = new com.yicore.engine.domain.po.YcJobTrigger();
            saved.setChainCode(spec.getChainCode()); saved.setExecutionUserId(1L);
            return saved;
        });
        ChainJobHandler jobs = new ChainJobHandler(executeService, admission, new ObjectMapper());

        http.debug(debugRequest("debug-chain"));
        webhook.trigger(
                webhookRequest("webhook-chain"),
                new WebhookRequestContext(
                        "settlement",
                        InteractionCryptoSuite.RSA_AES,
                        "fingerprint",
                        Instant.now(), 1L));
        jobs.execute(job("local-chain", "local"));
        jobs.execute(job("xxl-chain", "xxl"));

        assertEquals(4, executions.get());
    }



    private static YcDebugRequest debugRequest(String chainCode) {
        YcDebugRequest request = new YcDebugRequest();
        request.setChainName(chainCode);
        request.setParams(Map.of("source", chainCode));
        return request;
    }

    private static YcWebhookExecuteRequest webhookRequest(String chainCode) {
        YcWebhookExecuteRequest request = new YcWebhookExecuteRequest();
        request.setChainName(chainCode);
        request.setParams(Map.of("source", chainCode));
        request.setAsync(false);
        return request;
    }

    private static JobTriggerSpec job(String chainCode, String key) {
        JobTriggerSpec spec = new JobTriggerSpec();
        spec.setJobKey(key);
        spec.setChainCode(chainCode);
        return spec;
    }

    private static final String KEY = WebhookIdempotencyKey.storageKey(1L, "consumer-a", "same-order");
    private static final WebhookRequestContext CONTEXT = new WebhookRequestContext(
            "consumer-a", InteractionCryptoSuite.RSA_AES, "server-fingerprint", Instant.EPOCH, 1L);

    private final RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
    private final ChainRuntime runtime = mock(ChainRuntime.class);
    private final YcChainMapper chains = mock(YcChainMapper.class);
    private final YcExecLogMapper logs = mock(YcExecLogMapper.class);
    private final ExecutionFinalizationQueue queue = mock(ExecutionFinalizationQueue.class);
    private final AtomicLong ticker = new AtomicLong();
    private final InMemoryYcIdempotencyStore store = spy(new InMemoryYcIdempotencyStore(ticker::get));
    private YcBizExecuteServiceImpl service;
    private YcChain metadata;

    private void prepareWebhookAdmission() {
        metadata = new YcChain();
        metadata.setId(1L);
        metadata.setChainName("orders");
        metadata.setEnable(1);
        metadata.setPublishedVersionNo(5);
        metadata.setDelFlag("0");
        when(chains.selectOne(any())).thenReturn(metadata);
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(new CompiledChain("orders", "Orders", "5", null,
                List.of(), ExecutionLimits.defaults(), "hash-5"));
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        when(queue.reserve(any())).thenReturn(mock(ExecutionFinalizationQueue.Reservation.class));
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        ObjectMapper json = new ObjectMapper();
        PublishedChainExecutionFacade facade = new DefaultPublishedChainExecutionFacade(
                coordinator, runtime, chains, logs,
                new DatabaseTraceSink(mock(YcExecStepMapper.class), json, new TraceWorkspaceProperties()),
                new InputContractValidator(json), new OutputContractProjector(), json, queue);
        ((DefaultPublishedChainExecutionFacade) facade).setAdmission(mockAdmission());
        ((DefaultPublishedChainExecutionFacade) facade).setReleases(org.mockito.Mockito.mock(com.yicore.engine.runtime.registry.ReleaseDependencies.class));
        service = service(facade);
    }

    @Test
    void inputContractFailureTerminatesReservationBeforeBusiness() {
        prepareWebhookAdmission();
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(new CompiledChain("orders", "Orders", "5", null,
                List.of(new VariableDefinition("input.orderId", "string", VariableDirection.INPUT,
                        true, null, MergePolicy.REJECT, null, null)),
                ExecutionLimits.defaults(), "hash-5"));
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);

        assertPreBusinessFailure(EngineErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(logs);
    }

    @Test
    void finalizationFailureAfterBusinessDoesNotExecuteAgain() {
        prepareWebhookAdmission();
        when(runtime.execute(any(), any(), any())).thenAnswer(invocation -> {
            com.yicore.runtime.execute.ExecutionOptions options = invocation.getArgument(2);
            return new ExecutionResult(options.executionId(), "orders", "5", ExecutionStatus.SUCCEEDED,
                    Map.of(), null, List.of(), 1, false);
        });
        doThrow(new IllegalStateException("finalization unavailable"))
                .when(logs).updateById(any(YcExecLog.class));

        assertThrows(EnginePlatformException.class, () -> service.runWebhook(request(), CONTEXT));
        YcBizExecuteResultVO replay = service.runWebhook(request(), CONTEXT);

        assertTrue(replay.getIdempotentReplay());
        assertEquals(YcBizExecuteResultVO.ACCEPTED, replay.getStatus());
        verify(runtime, times(1)).execute(any(), any(), any());
        verify(store, never()).remove(anyString());
    }

    @Test
    void preBusinessFailureCannotOverwriteAReacquiredReservation() {
        prepareWebhookAdmission();
        IdempotencyRecord replacement = new IdempotencyRecord();
        replacement.setExecId(999L);
        replacement.setTraceId("trace-new-owner");
        replacement.setStatus(YcBizExecuteResultVO.ACCEPTED);
        EnginePlatformException original = new EnginePlatformException(
                EngineErrorCode.REGISTRY_UNAVAILABLE, "registry unavailable");
        when(coordinator.acquireDeployed("production", "orders")).thenAnswer(invocation -> {
            ticker.set(Duration.ofHours(24).toNanos());
            assertTrue(store.tryBegin(KEY, replacement, Duration.ofHours(24)));
            throw original;
        });

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.runWebhook(request(), CONTEXT));

        assertSame(original, failure);
        assertEquals(replacement, store.get(KEY));
        assertEquals(1, failure.getSuppressed().length);
        assertInstanceOf(YcIdempotencyStoreException.class, failure.getSuppressed()[0]);
        verify(store, never()).remove(anyString());
    }

    @Test
    void preBusinessCompletionFailurePreservesOriginalFailureAndReservation() {
        prepareWebhookAdmission();
        EnginePlatformException original = new EnginePlatformException(
                EngineErrorCode.REGISTRY_UNAVAILABLE, "registry unavailable");
        when(coordinator.acquireDeployed("production", "orders")).thenThrow(original);
        YcIdempotencyStoreException completionFailure = new YcIdempotencyStoreException(
                "store unavailable", null);
        doThrow(completionFailure).when(store).complete(eq(KEY), any(), any());

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.runWebhook(request(), CONTEXT));

        assertSame(original, failure);
        assertSame(completionFailure, failure.getSuppressed()[0]);
        YcBizExecuteResultVO replay = service.runWebhook(request(), CONTEXT);
        assertEquals(YcBizExecuteResultVO.ACCEPTED, replay.getStatus());
        assertTrue(replay.getIdempotentReplay());
        verify(coordinator, times(1)).acquireDeployed("production", "orders");
        verifyNoInteractions(runtime);
        verify(store, never()).remove(anyString());
    }

    private void assertPreBusinessFailure(EngineErrorCode expected) {
        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.runWebhook(request(), CONTEXT));
        assertEquals(expected, failure.code());
        IdempotencyRecord record = store.get(KEY);
        assertEquals(YcBizExecuteResultVO.FAILED, record.getStatus());
        assertEquals(Boolean.FALSE, record.getSuccess());
        assertNotNull(record.getTraceId());
        assertNotNull(record.getExecId());
        YcBizExecuteResultVO replay = service.runWebhook(request(), CONTEXT);
        assertTrue(replay.getIdempotentReplay());
        assertEquals(YcBizExecuteResultVO.FAILED, replay.getStatus());
        assertEquals(String.valueOf(record.getExecId()), replay.getExecId());
        verifyNoInteractions(runtime);
        verify(store, never()).remove(anyString());
    }

    private YcBizExecuteServiceImpl service(PublishedChainExecutionFacade facade) {
        var configuredService = new YcBizExecuteServiceImpl(new YcExecuteServiceImpl(facade), store,
                mock(EncryptedWebhookCallbackDispatcher.class), new ExecutionProperties(),
                mock(AsyncExecutionJobService.class));
        configuredService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        return configuredService;
    }

    private static com.yicore.engine.security.ExecutionAdmission mockAdmission() {
        var admission = mock(com.yicore.engine.security.ExecutionAdmission.class,
                invocation -> "flowTenant".equals(invocation.getMethod().getName())
                        ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
        when(admission.deployedVersion(anyString(), anyString()))
                .thenReturn(new com.yicore.engine.security.ExecutionAdmission.Deployment("5", "hash-5"));
        return admission;
    }

    private static YcWebhookExecuteRequest request() {
        YcWebhookExecuteRequest request = new YcWebhookExecuteRequest();
        request.setChainName("orders");
        request.setIdempotencyKey("same-order");
        return request;
    }

    @ParameterizedTest
    @CsvSource({"missing, RESOURCE_NOT_FOUND", "disabled, INVALID_REQUEST", "unpublished, INVALID_REQUEST",
            "registry, REGISTRY_UNAVAILABLE", "persistence, PERSISTENCE_FAILED", "runtime, REGISTRY_UNAVAILABLE"})
    void rejectedAdmissionTerminatesReservation(String stage, EngineErrorCode expected) {
        prepareWebhookAdmission();
        switch (stage) {
            case "missing" -> when(chains.selectOne(any())).thenReturn(null);
            case "disabled" -> doAnswer(invocation -> {
                metadata.setEnable(0);
                return invocation.callRealMethod();
            }).when(store).tryBegin(eq(KEY), any(), any());
            case "unpublished" -> metadata.setPublishedVersionNo(null);
            case "registry" -> when(coordinator.acquireDeployed("production", "orders"))
                    .thenThrow(new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, "registry unavailable"));
            case "persistence" -> when(logs.insert(any(YcExecLog.class)))
                    .thenThrow(new IllegalStateException("jdbc-secret"));
            case "runtime" -> service = service(new DisabledPublishedChainExecutionFacade());
            default -> throw new AssertionError(stage);
        }
        assertPreBusinessFailure(expected);
        if (stage.equals("persistence")) assertFalse(store.get(KEY).getMessage().contains("jdbc-secret"));
    }
}
