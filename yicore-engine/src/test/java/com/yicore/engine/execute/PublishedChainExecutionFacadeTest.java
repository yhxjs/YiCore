/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.contract.InputContractValidator;
import com.yicore.engine.contract.OutputContractProjector;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.registry.RegistryIdentity;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.runtime.registry.RuntimeRegistryLease;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.trace.ExecutionFinalizationCommand;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.TraceStatus;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PublishedChainExecutionFacadeTest {
    @Test void queuedSnapshotCannotSilentlySwitchToAnotherPublishedVersion() {
        var coordinator = mock(RuntimeRegistryCoordinator.class); var runtime = mock(ChainRuntime.class);
        var chains = mock(YcChainMapper.class); var logs = mock(YcExecLogMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        var facade = facade(coordinator, runtime, chains, logs, mock(YcExecStepMapper.class));
        var options = YcExecuteOptions.builder().pinnedVersion("4").pinnedHash("hash-4").build();
        var error = assertThrows(com.yicore.common.exception.BizException.class, () -> facade.execute("orders", Map.of(), options));
        assertEquals(409, error.getCode()); verifyNoInteractions(coordinator, runtime, logs);
    }

    @Test
    void facadeIsAnInterface() {
        assertTrue(PublishedChainExecutionFacade.class.isInterface());
    }

    @Test
    void pinsPublishedSnapshotAndUsesTraceIdAsRuntimeExecutionId() {
        CompiledChain compiled = chain();
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.generation()).thenReturn(7L);
        when(lease.chain()).thenReturn(compiled);
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 11L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);

        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenReturn(new ExecutionResult(
                "trace-fixed", "orders", "5", ExecutionStatus.SUCCEEDED,
                Map.of("summary", Map.of("ok", true), "secret", "hidden"), null, List.of(), 3, false));

        YcChainMapper chains = mock(YcChainMapper.class);
        YcChain metadata = metadata();
        when(chains.selectOne(any())).thenReturn(metadata);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);

        PublishedChainExecutionFacade facade = facade(
                coordinator, runtime, chains, logs, mock(YcExecStepMapper.class));
        YcExecuteOptions options = YcExecuteOptions.builder()
                .preassignedTraceId("trace-fixed")
                .preassignedExecId(91L)
                .build();

        YcExecuteResult result = facade.execute("orders", Map.of(), options);

        assertEquals("trace-fixed", result.traceId());
        assertEquals("trace-fixed", result.toResponse().getTraceId());
        assertEquals("5", result.chainVersion());
        assertEquals("hash-5", result.compiledHash());
        assertEquals(Map.of("summary", Map.of("ok", true)), result.output());
        ArgumentCaptor<com.yicore.runtime.compile.CompiledChain> chainCaptor =
                ArgumentCaptor.forClass(CompiledChain.class);
        verify(runtime).execute(chainCaptor.capture(), any(), any());
        assertSame(compiled, chainCaptor.getValue());
        verify(lease).close();
    }

    @Test
    void optionsCarriedCancellationSourceIsForwardedToRuntimeAndDefaultCreatesOne() {
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        AtomicReference<com.yicore.runtime.execute.ExecutionOptions> runtimeOptions =
                new AtomicReference<>();
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenAnswer(invocation -> {
            com.yicore.runtime.execute.ExecutionOptions invoked =
                    invocation.getArgument(2);
            runtimeOptions.set(invoked);
            return new ExecutionResult(
                    invoked.executionId(), "orders", "5", ExecutionStatus.SUCCEEDED,
                    Map.of("summary", Map.of("ok", true)), null, List.of(), 2, false);
        });
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);
        PublishedChainExecutionFacade facade = facade(
                coordinator, runtime, chains, logs, mock(YcExecStepMapper.class));

        CancellationSource provided = new CancellationSource();
        facade.execute("orders", Map.of(), YcExecuteOptions.builder()
                .preassignedTraceId("trace-cancel")
                .preassignedExecId(96L)
                .cancellationSource(provided)
                .build());
        assertSame(provided, runtimeOptions.get().cancellationSource());

        facade.execute("orders", Map.of(), YcExecuteOptions.builder()
                .preassignedTraceId("trace-cancel-2")
                .preassignedExecId(97L)
                .build());
        CancellationSource defaulted = runtimeOptions.get().cancellationSource();
        assertNotNull(defaulted);
        assertNotSame(provided, defaulted);

        provided.cancel("lease lost");
        assertTrue(provided.token().isCancelled());
        assertFalse(defaulted.token().isCancelled());
    }

    @Test
    void runningInsertFailureDoesNotInvokeRuntime() {
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        ChainRuntime runtime = mock(ChainRuntime.class);
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        doThrow(new RuntimeException("db down")).when(logs).insert(any(YcExecLog.class));

        PublishedChainExecutionFacade facade = facade(
                coordinator, runtime, chains, logs, mock(YcExecStepMapper.class));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> facade.execute("orders", Map.of(), YcExecuteOptions.builder().build()));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
        verifyNoInteractions(runtime);
        verify(lease).close();
    }

    @Test
    void rejectedDurableFinalizationIsReportedAsPersistenceFailure() {
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenAnswer(invocation -> {
            com.yicore.runtime.execute.ExecutionOptions runtimeOptions = invocation.getArgument(2);
            runtimeOptions.traceSink().accept(new TraceEvent(
                    1, TraceEventType.CHAIN_STARTED, "trace-safe", "orders", "5",
                    null, Instant.EPOCH, 0, 0, Map.of(), null));
            return new ExecutionResult(
                    "trace-safe", "orders", "5", ExecutionStatus.SUCCEEDED,
                    Map.of("summary", Map.of("ok", true)), null, List.of(), 2, false);
        });
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        doThrow(new RuntimeException("finalization failed"))
                .when(logs).updateById(any(YcExecLog.class));
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        doThrow(new RuntimeException("step failed"))
                .when(steps).insertBatchBySequenceIfAbsent(any());

        ExecutionFinalizationQueue finalizationQueue = mock(ExecutionFinalizationQueue.class);
        when(finalizationQueue.enqueue(any(ExecutionFinalizationCommand.class))).thenReturn(false);
        EnginePlatformException failure = assertThrows(EnginePlatformException.class, () -> facade(
                coordinator, runtime, chains, logs, steps, finalizationQueue).execute(
                "orders", Map.of(), YcExecuteOptions.builder()
                        .preassignedTraceId("trace-safe")
                        .preassignedExecId(92L)
                        .build()));
        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
        ArgumentCaptor<ExecutionFinalizationCommand> commandCaptor =
                ArgumentCaptor.forClass(ExecutionFinalizationCommand.class);
        verify(finalizationQueue).enqueue(commandCaptor.capture());
        ExecutionFinalizationCommand command = commandCaptor.getValue();
        assertEquals("trace-safe", command.traceId());
        assertTrue(command.success());
        assertEquals(TraceStatus.INCOMPLETE, command.traceStatus());
        assertEquals(0L, command.lastEventSequence());
    }

    @Test
    void stepFailureStillPersistsRealSuccessAsIncompleteWithoutEnqueueingFinalization() {
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenAnswer(invocation -> {
            com.yicore.runtime.execute.ExecutionOptions runtimeOptions = invocation.getArgument(2);
            runtimeOptions.traceSink().accept(new TraceEvent(
                    1, TraceEventType.CHAIN_STARTED, "trace-main-finalized", "orders", "5",
                    null, Instant.EPOCH, 0, 0, Map.of(), null));
            return new ExecutionResult(
                    "trace-main-finalized", "orders", "5", ExecutionStatus.SUCCEEDED,
                    Map.of("summary", Map.of("ok", true)), null, List.of(), 2, false);
        });
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        doThrow(new RuntimeException("step failed"))
                .when(steps).insertBatchBySequenceIfAbsent(any());
        ExecutionFinalizationQueue finalizationQueue = mock(ExecutionFinalizationQueue.class);

        YcExecuteResult result = facade(
                coordinator, runtime, chains, logs, steps, finalizationQueue).execute(
                "orders", Map.of(), YcExecuteOptions.builder()
                        .preassignedTraceId("trace-main-finalized")
                        .preassignedExecId(94L)
                        .build());

        assertEquals(Boolean.TRUE, result.success());
        assertEquals("INCOMPLETE", result.traceStatus());
        ArgumentCaptor<YcExecLog> patch = ArgumentCaptor.forClass(YcExecLog.class);
        verify(logs).updateById(patch.capture());
        assertEquals(1, patch.getValue().getSuccess());
        assertEquals(null, patch.getValue().getErrorMsg());
        assertEquals("INCOMPLETE", patch.getValue().getTraceStatus());
        assertEquals(0L, patch.getValue().getLastEventSequence());
        verify(finalizationQueue, never()).enqueue(any());
    }

    @Test
    void expiredExecutionBudgetSkipsTraceInsertAndMarksTraceIncomplete() {
        CompiledChain defaults = chain();
        CompiledChain shortChain = new CompiledChain(
                defaults.code(), defaults.name(), defaults.version(), defaults.root(),
                defaults.variables(), new ExecutionLimits(5, 1000, 16, 32, 10_000,
                10L * 1024 * 1024), defaults.semanticHash());
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(shortChain);
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenAnswer(invocation -> {
            Thread.sleep(20);
            com.yicore.runtime.execute.ExecutionOptions options = invocation.getArgument(2);
            options.traceSink().accept(new TraceEvent(
                    1, TraceEventType.CHAIN_STARTED, "trace-expired", "orders", "5",
                    null, Instant.EPOCH, 0, 0, Map.of(), null));
            return new ExecutionResult(
                    "trace-expired", "orders", "5", ExecutionStatus.SUCCEEDED,
                    Map.of(), null, List.of(), 20, false);
        });
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);
        YcExecStepMapper steps = mock(YcExecStepMapper.class);

        YcExecuteResult result = facade(coordinator, runtime, chains, logs, steps).execute(
                "orders", Map.of(), YcExecuteOptions.builder()
                        .preassignedTraceId("trace-expired")
                        .preassignedExecId(95L)
                        .build());

        verifyNoInteractions(steps);
        assertEquals("INCOMPLETE", result.traceStatus());
    }

    @Test
    void failedExecutionKeepsStableErrorCodeInFinalizationRetry() {
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenThrow(new RuntimeException("boom"));
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        doThrow(new RuntimeException("finalization failed"))
                .when(logs).updateById(any(YcExecLog.class));
        ExecutionFinalizationQueue finalizationQueue = mock(ExecutionFinalizationQueue.class);
        when(finalizationQueue.enqueue(any(ExecutionFinalizationCommand.class))).thenReturn(true);

        assertThrows(EnginePlatformException.class, () -> facade(
                coordinator, runtime, chains, logs, mock(YcExecStepMapper.class),
                finalizationQueue).execute("orders", Map.of(), null));

        ArgumentCaptor<ExecutionFinalizationCommand> commandCaptor =
                ArgumentCaptor.forClass(ExecutionFinalizationCommand.class);
        verify(finalizationQueue).enqueue(commandCaptor.capture());
        assertEquals(EngineErrorCode.VALIDATION_FAILED.name(),
                commandCaptor.getValue().errorCode());
    }

    @Test
    void persistedRequestAndResponseUseStructuredBoundedSanitization() {
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        Map<String, Object> sensitivePayload = Map.of(
                "password", "password-value",
                "scriptSource", "return credential",
                "exceptionClass", "java.lang.IllegalStateException",
                "stackTrace", "at com.example.Worker.run(Worker.java:10)",
                "nested", deeplyNested(10));
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenReturn(new ExecutionResult(
                "trace-sanitized", "orders", "5", ExecutionStatus.SUCCEEDED,
                Map.of("summary", Map.of(
                        "token", "response-token",
                        "payload", Collections.nCopies(400, "中".repeat(100)))),
                null, List.of(), 3, false));
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);
        ObjectMapper json = new ObjectMapper();

        facade(coordinator, runtime, chains, logs, mock(YcExecStepMapper.class)).execute(
                "orders", sensitivePayload, YcExecuteOptions.builder()
                        .preassignedTraceId("trace-sanitized")
                        .preassignedExecId(93L)
                        .build());

        ArgumentCaptor<YcExecLog> running = ArgumentCaptor.forClass(YcExecLog.class);
        verify(logs).insert(running.capture());
        assertSanitizedJson(json, running.getValue().getRequestJson());
        assertFalse(running.getValue().getRequestJson().contains("password-value"));
        assertFalse(running.getValue().getRequestJson().contains("return credential"));
        assertFalse(running.getValue().getRequestJson().contains("IllegalStateException"));
        assertFalse(running.getValue().getRequestJson().contains("Worker.java"));
        assertTrue(running.getValue().getRequestJson().contains("[TRUNCATED]"));

        ArgumentCaptor<YcExecLog> completed = ArgumentCaptor.forClass(YcExecLog.class);
        verify(logs).updateById(completed.capture());
        assertSanitizedJson(json, completed.getValue().getResponseJson());
        assertFalse(completed.getValue().getResponseJson().contains("response-token"));
    }

    @Test
    void disabledOrUnpublishedMetadataStopsBeforeRegistryAccess() {
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        YcChainMapper chains = mock(YcChainMapper.class);
        YcChain disabled = metadata();
        disabled.setEnable(0);
        when(chains.selectOne(any())).thenReturn(disabled);
        PublishedChainExecutionFacade facade = facade(
                coordinator, mock(ChainRuntime.class), chains,
                mock(YcExecLogMapper.class), mock(YcExecStepMapper.class));

        EnginePlatformException disabledFailure = assertThrows(EnginePlatformException.class,
                () -> facade.execute("orders", Map.of(), null));
        assertEquals(EngineErrorCode.INVALID_REQUEST, disabledFailure.code());
        verifyNoInteractions(coordinator);

        YcChain unpublished = metadata();
        unpublished.setPublishedVersionNo(null);
        when(chains.selectOne(any())).thenReturn(unpublished);
        EnginePlatformException unpublishedFailure = assertThrows(EnginePlatformException.class,
                () -> facade.execute("orders", Map.of(), null));
        assertEquals(EngineErrorCode.INVALID_REQUEST, unpublishedFailure.code());
        verifyNoInteractions(coordinator);
    }

    @Test
    void registryReadinessFailureDoesNotCreateRunningRecord() {
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenThrow(new EnginePlatformException(
                EngineErrorCode.REGISTRY_UNAVAILABLE, "not ready"));
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        PublishedChainExecutionFacade facade = facade(
                coordinator, mock(ChainRuntime.class), chains,
                logs, mock(YcExecStepMapper.class));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> facade.execute("orders", Map.of(), null));

        assertEquals(EngineErrorCode.REGISTRY_UNAVAILABLE, failure.code());
        verifyNoInteractions(logs);
    }

    @Test
    void losslessCheckpointPrecedesTerminalLogAndFailureLeavesExecutionUnfinished() {
        RuntimeRegistryLease lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(chain());
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        Map<String, Object> output = Map.of("summary", Map.of(
                "accessToken", "synthetic-value", "large", "x".repeat(70_000),
                "nested", deeplyNested(12)));
        ChainRuntime runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenReturn(new ExecutionResult(
                "trace-checkpoint", "orders", "5", ExecutionStatus.SUCCEEDED,
                output, null, List.of(), 3, false));
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        when(logs.updateById(any(YcExecLog.class))).thenReturn(1);
        PublishedChainExecutionFacade facade = facade(
                coordinator, runtime, chains, logs, mock(YcExecStepMapper.class));
        AtomicReference<YcExecuteResult> checkpoint = new AtomicReference<>();
        when(logs.updateById(any(YcExecLog.class))).thenAnswer(invocation -> {
            assertNotNull(checkpoint.get(), "complete result must precede terminal log");
            assertEquals(output, checkpoint.get().output());
            assertEquals("\"[TRUNCATED]\"", ((YcExecLog) invocation.getArgument(0)).getResponseJson());
            return 1;
        });
        YcExecuteOptions options = YcExecuteOptions.builder()
                .preassignedTraceId("trace-checkpoint").preassignedExecId(91L)
                .resultCheckpoint(checkpoint::set).build();
        assertEquals(output, facade.execute("orders", Map.of(), options).output());

        org.mockito.Mockito.clearInvocations(logs);
        options.setResultCheckpoint(result -> { throw new IllegalStateException("checkpoint unavailable"); });
        assertThrows(IllegalStateException.class, () -> facade.execute("orders", Map.of(), options));
        verify(logs, never()).updateById(any(YcExecLog.class));
    }

    private static PublishedChainExecutionFacade facade(
            RuntimeRegistryCoordinator coordinator,
            ChainRuntime runtime,
            YcChainMapper chains,
            YcExecLogMapper logs,
            YcExecStepMapper steps) {
        return facade(coordinator, runtime, chains, logs, steps,
                mock(ExecutionFinalizationQueue.class));
    }

    @Test
    void exhaustedFinalizationCapacityRejectsBeforeBusinessExecution() {
        RuntimeRegistryCoordinator coordinator = mock(RuntimeRegistryCoordinator.class);
        ChainRuntime runtime = mock(ChainRuntime.class);
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        YcChainMapper chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata());
        ExecutionFinalizationQueue queue = mock(ExecutionFinalizationQueue.class);
        PublishedChainExecutionFacade facade = new DefaultPublishedChainExecutionFacade(
                coordinator, runtime, chains, logs,
                new DatabaseTraceSink(mock(YcExecStepMapper.class), new ObjectMapper(), new TraceWorkspaceProperties()),
                new InputContractValidator(new ObjectMapper()),
                new OutputContractProjector(), new ObjectMapper(), queue);
        ((DefaultPublishedChainExecutionFacade) facade).setAdmission(mockAdmission());
        ((DefaultPublishedChainExecutionFacade) facade).setReleases(org.mockito.Mockito.mock(com.yicore.engine.runtime.registry.ReleaseDependencies.class));

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> facade.execute("orders", Map.of(), null));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
        verifyNoInteractions(coordinator, runtime, logs);
    }

    private static PublishedChainExecutionFacade facade(
            RuntimeRegistryCoordinator coordinator,
            ChainRuntime runtime,
            YcChainMapper chains,
            YcExecLogMapper logs,
            YcExecStepMapper steps,
            ExecutionFinalizationQueue finalizationQueue) {
        when(finalizationQueue.reserve(any())).thenReturn(mock(ExecutionFinalizationQueue.Reservation.class));
        var configuredService = new DefaultPublishedChainExecutionFacade(
                coordinator, runtime, chains, logs,
                new DatabaseTraceSink(steps, new ObjectMapper(), new TraceWorkspaceProperties()),
                new InputContractValidator(new ObjectMapper()),
                new OutputContractProjector(), new ObjectMapper(), finalizationQueue);
        ((DefaultPublishedChainExecutionFacade) configuredService).setAdmission(mockAdmission());
        ((DefaultPublishedChainExecutionFacade) configuredService).setReleases(org.mockito.Mockito.mock(com.yicore.engine.runtime.registry.ReleaseDependencies.class));
        return configuredService;
    }

    private static CompiledChain chain() {
        return new CompiledChain(
                "orders", "Orders", "5", null,
                List.of(new VariableDefinition(
                        "output.summary", "json", VariableDirection.OUTPUT, false,
                        null, MergePolicy.REJECT, null, "summary")),
                ExecutionLimits.defaults(), "hash-5");
    }

    private static com.yicore.engine.security.ExecutionAdmission mockAdmission() {
        var admission = mock(com.yicore.engine.security.ExecutionAdmission.class,
                invocation -> "flowTenant".equals(invocation.getMethod().getName())
                        ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
        when(admission.deployedVersion(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new com.yicore.engine.security.ExecutionAdmission.Deployment("5", "hash-5"));
        return admission;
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

    private static Map<String, Object> deeplyNested(int depth) {
        Map<String, Object> value = Map.of("leaf", "visible");
        for (int index = 0; index < depth; index++) {
            value = Map.of("level", value);
        }
        return value;
    }

    private static void assertSanitizedJson(ObjectMapper json, String value) {
        assertDoesNotThrow(() -> json.readTree(value));
        assertTrue(value.getBytes(StandardCharsets.UTF_8).length <= 65_536);
    }
}
