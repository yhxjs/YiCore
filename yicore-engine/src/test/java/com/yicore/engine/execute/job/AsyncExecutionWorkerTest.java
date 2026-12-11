/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.cluster.RegistryInstanceId;
import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.DefaultPublishedChainExecutionFacade;
import com.yicore.engine.contract.InputContractValidator;
import com.yicore.engine.contract.OutputContractProjector;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.registry.RegistryIdentity;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.runtime.registry.RuntimeRegistryLease;
import com.yicore.engine.service.impl.YcExecuteServiceImpl;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.service.YcExecuteService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.yicore.engine.execute.job.ExecutionJobFailureStage.CALLBACK;
import static com.yicore.engine.execute.job.ExecutionJobFailureStage.EXECUTION;
import static com.yicore.engine.execute.job.ExecutionJobStatus.FAILED;
import static com.yicore.engine.execute.job.ExecutionJobStatus.INDETERMINATE;
import static com.yicore.engine.execute.job.ExecutionJobStatus.SUCCEEDED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AsyncExecutionWorkerTest {

    private static final Instant NOW = Instant.parse("2026-08-05T02:00:00Z");
    private static final String OWNER = "worker-a";
    private static final String CLAIM_OWNER = OWNER + ":claim-42";

    @Mock
    private AsyncExecutionLeaseService leases;
    @Mock
    private AsyncExecutionRecoveryService recovery;
    @Mock
    private YcExecuteService executeService;
    @Mock
    private EncryptedWebhookCallbackDispatcher deliveries;
    @Mock
    private RegistryInstanceId instanceId;

    private AsyncExecutionPayloadCodec codec;
    private InteractionMasterKeyCipher cipher;
    private ExecutionProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private AsyncExecutionWorker worker;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        cipher = new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(key));
        codec = new AsyncExecutionPayloadCodec(objectMapper, cipher);
        properties = new ExecutionProperties();
        properties.getAsync().setBackoffMs("5000,30000,300000");
        meterRegistry = new SimpleMeterRegistry();
        when(instanceId.get()).thenReturn(OWNER);
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                Runnable::run,
                Clock.fixed(NOW, ZoneOffset.UTC));
        worker.setOperationalMetrics(new OperationalMetrics(meterRegistry));
    }

    @Test
    void pollingClaimsDueJobWithConfiguredLease() {
        YcExecutionJob job = claimedJob(1, codec.encryptResult(result(true, "done")));
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(job)
                .thenReturn(null);
        when(leases.finishOwned(
                42L, CLAIM_OWNER, SUCCEEDED, null, null, null, null, NOW))
                .thenReturn(true);

        assertEquals(1, worker.poll());

        verify(leases, times(2)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
        assertEquals(1, jobMetric("claimed"));
        assertEquals(1, jobMetric("succeeded"));
    }

    @Test
    void pollingFillsAvailableExecutionCapacityInOneRun() {
        properties.getAsync().setCorePoolSize(3);
        properties.getAsync().setMaxPoolSize(3);
        properties.getAsync().setQueueCapacity(0);
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                submissions::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        worker.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        String resultCiphertext = codec.encryptResult(result(true, "done"));
        YcExecutionJob first = claimedJob(1, resultCiphertext);
        YcExecutionJob second = claimedJob(1, resultCiphertext);
        YcExecutionJob third = claimedJob(1, resultCiphertext);
        first.setExecId(41L);
        second.setExecId(42L);
        third.setExecId(43L);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, second, third);

        assertEquals(3, worker.poll());

        assertEquals(3, submissions.size());
        verify(leases, times(3)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
        assertEquals(3, jobMetric("claimed"));
    }

    @Test
    void oldClaimFinallyDoesNotRemoveReclaimedJobFromHeartbeat() {
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService,
                deliveries, properties, instanceId, submissions::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        String checkpoint = codec.encryptResult(result(true, "done"));
        YcExecutionJob first = claimedJob(1, checkpoint);
        YcExecutionJob reclaimed = claimedJob(2, checkpoint);
        reclaimed.setLeaseOwner(OWNER + ":reclaimed");
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, null, reclaimed, null);
        when(leases.renewOwnedLease(42L, reclaimed.getLeaseOwner(), NOW.plusSeconds(60), NOW))
                .thenReturn(true);

        assertEquals(1, worker.poll());
        assertEquals(1, worker.poll());
        submissions.get(0).run();
        worker.stopClaiming();

        assertEquals(1, worker.renewLeases());
        verify(leases).finishOwned(42L, first.getLeaseOwner(), SUCCEEDED,
                null, null, null, null, NOW);
        verify(leases).renewOwnedLease(42L, reclaimed.getLeaseOwner(), NOW.plusSeconds(60), NOW);
    }

    @Test
    void pollingUsesMaxThreadsAndQueueAsLocalCapacity() {
        properties.getAsync().setCorePoolSize(1);
        properties.getAsync().setMaxPoolSize(3);
        properties.getAsync().setQueueCapacity(2);
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                submissions::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        String resultCiphertext = codec.encryptResult(result(true, "done"));
        YcExecutionJob first = claimedJob(1, resultCiphertext);
        YcExecutionJob second = claimedJob(1, resultCiphertext);
        YcExecutionJob third = claimedJob(1, resultCiphertext);
        YcExecutionJob fourth = claimedJob(1, resultCiphertext);
        YcExecutionJob fifth = claimedJob(1, resultCiphertext);
        first.setExecId(41L);
        second.setExecId(42L);
        third.setExecId(43L);
        fourth.setExecId(44L);
        fifth.setExecId(45L);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, second, third, fourth, fifth);

        assertEquals(5, worker.poll());

        assertEquals(5, submissions.size());
        verify(leases, times(5)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
    }

    @Test
    void heartbeatRenewsOnlyActiveJobAfterClaimsStop() {
        AtomicReference<Runnable> submitted = new AtomicReference<>();
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                submitted::set,
                Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob job = claimedJob(1, codec.encryptResult(result(true, "done")));
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(job)
                .thenReturn(null);
        when(leases.renewOwnedLease(42L, CLAIM_OWNER, NOW.plusSeconds(60), NOW))
                .thenReturn(true);

        assertEquals(1, worker.poll());
        worker.stopClaiming();

        assertEquals(1, worker.renewLeases());

        verify(leases).renewOwnedLease(42L, CLAIM_OWNER, NOW.plusSeconds(60), NOW);
        assertEquals(0, worker.poll());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lostQueuedClaimDoesNotStartExecutionOrDispatchCheckpointedResult(boolean checkpointed) {
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService,
                deliveries, properties, instanceId, submissions::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob job = claimedJob(1, checkpointed ? codec.encryptResult(result(true, "done")) : null);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60))).thenReturn(job, null);
        lenient().when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        lenient().when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(result(true, "done"));

        assertEquals(1, worker.poll());
        assertEquals(0, worker.renewLeases());
        submissions.get(0).run();

        verifyNoInteractions(recovery, executeService, deliveries);
        verify(leases, never()).checkpointResult(any(), any(), any(), any());
        verify(leases, never()).finishOwned(any(), any(), any(), any(), any(), any(), any(), any());
        assertFalse(worker.activeExecutionTracked(42L));
    }

    @Test
    void lostQueuedClaimCannotAffectReclaimedExecutionOrItsHeartbeat() {
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService,
                deliveries, properties, instanceId, submissions::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob first = claimedJob(1, null);
        YcExecutionJob reclaimed = claimedJob(2, null);
        reclaimed.setLeaseOwner(OWNER + ":reclaimed");
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, null, reclaimed, null);
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(result(true, "done"));
        when(leases.renewOwnedLease(42L, first.getLeaseOwner(), NOW.plusSeconds(60), NOW))
                .thenReturn(false);
        when(leases.renewOwnedLease(42L, reclaimed.getLeaseOwner(), NOW.plusSeconds(60), NOW))
                .thenReturn(true);
        when(leases.checkpointResult(eq(42L), eq(reclaimed.getLeaseOwner()), any(), eq(NOW)))
                .thenReturn(true);

        assertEquals(1, worker.poll());
        assertEquals(0, worker.renewLeases());
        assertEquals(1, worker.poll());
        submissions.get(0).run();
        assertEquals(1, worker.renewLeases());
        submissions.get(1).run();

        ArgumentCaptor<YcExecuteOptions> options = ArgumentCaptor.forClass(YcExecuteOptions.class);
        verify(executeService).execute(any(YcDebugRequest.class), options.capture());
        assertFalse(options.getValue().getCancellationSource().token().isCancelled());
        verify(leases, never()).checkpointResult(eq(42L), eq(first.getLeaseOwner()), any(), any());
        assertFalse(worker.activeExecutionTracked(42L));
    }

    @Test
    void shutdownBeforeQueuedClaimStartsPreventsExecutionAndCallbackDispatch() {
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService,
                deliveries, properties, instanceId, submissions::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob job = claimedJob(1, codec.encryptResult(result(true, "done")));
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60))).thenReturn(job, null);

        assertEquals(1, worker.poll());
        worker.stopClaiming();
        submissions.get(0).run();

        verifyNoInteractions(recovery, executeService, deliveries);
        assertFalse(worker.activeExecutionTracked(42L));
        assertEquals(0, worker.poll());
    }

    @Test
    void stoppingPreventsNewClaimsWhenNoWorkIsActive() {
        worker.stopClaiming();

        assertEquals(0, worker.poll());
        assertEquals(0, worker.renewLeases());
        verifyNoInteractions(leases, executeService, deliveries);
    }

    @Test
    void dedicatedHeartbeatExecutorRenewsUntilShutdown() throws Exception {
        properties.getAsync().setHeartbeatDelayMs(10);
        AtomicReference<Runnable> submitted = new AtomicReference<>();
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                submitted::set,
                Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob job = claimedJob(1, codec.encryptResult(result(true, "done")));
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(job)
                .thenReturn(null);
        when(leases.renewOwnedLease(42L, CLAIM_OWNER, NOW.plusSeconds(60), NOW))
                .thenReturn(true);

        assertEquals(1, worker.poll());
        worker.startHeartbeat();
        try {
            verify(leases, timeout(2000).atLeast(2))
                    .renewOwnedLease(42L, CLAIM_OWNER, NOW.plusSeconds(60), NOW);
        } finally {
            worker.stopClaiming();
        }
    }

    @Test
    void leaseRenewalFailureCancelsTheInFlightExecution() throws Exception {
        CountDownLatch insideExecution = new CountDownLatch(1);
        CountDownLatch releaseExecution = new CountDownLatch(1);
        AtomicReference<YcExecuteOptions> capturedOptions = new AtomicReference<>();
        AtomicReference<Thread> processor = new AtomicReference<>();
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                command -> {
                    Thread thread = new Thread(command);
                    processor.set(thread);
                    thread.start();
                },
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    capturedOptions.set(invocation.getArgument(1));
                    insideExecution.countDown();
                    releaseExecution.await(5, TimeUnit.SECONDS);
                    return result(true, "done");
                });
        YcExecutionJob job = claimedJob(1, null);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(job)
                .thenReturn(null);

        assertEquals(1, worker.poll());
        assertTrue(insideExecution.await(5, TimeUnit.SECONDS));
        assertTrue(worker.activeExecutionTracked(42L));

        when(leases.renewOwnedLease(42L, CLAIM_OWNER, NOW.plusSeconds(60), NOW)).thenReturn(false);
        assertEquals(0, worker.renewLeases());

        assertNotNull(capturedOptions.get().getCancellationSource());
        assertTrue(capturedOptions.get().getCancellationSource().token().isCancelled());
        assertEquals("lease lost",
                capturedOptions.get().getCancellationSource().token().reason());

        releaseExecution.countDown();
        processor.get().join(5000);
        assertFalse(worker.activeExecutionTracked(42L));
        verify(leases, never()).checkpointResult(any(), any(), any(), any());
        verifyNoInteractions(deliveries);
    }

    @Test
    void completingExecutionClearsTheTrackedCancellationHandle() {
        AtomicReference<YcExecuteOptions> capturedOptions = new AtomicReference<>();
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    capturedOptions.set(invocation.getArgument(1));
                    return result(true, "done");
                });
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW)))
                .thenReturn(true);

        worker.process(claimedJob(1, null));

        assertFalse(worker.activeExecutionTracked(42L));
        assertNotNull(capturedOptions.get().getCancellationSource());
        assertFalse(capturedOptions.get().getCancellationSource().token().isCancelled());
    }

    @Test
    void staleHeartbeatFailureCancelsOnlyItsClaimAfterReclaimDuringRenewal() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch currentStarted = new CountDownLatch(1);
        CountDownLatch releaseExecutions = new CountDownLatch(1);
        AtomicInteger submissions = new AtomicInteger();
        List<Thread> processors = new ArrayList<>();
        AtomicReference<YcExecuteOptions> oldOptions = new AtomicReference<>();
        AtomicReference<YcExecuteOptions> currentOptions = new AtomicReference<>();
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService,
                deliveries, properties, instanceId, command -> {
                    Thread thread = new Thread(command, submissions.incrementAndGet() == 1 ? "old-claim" : "current-claim");
                    processors.add(thread);
                    thread.start();
                }, Clock.fixed(NOW, ZoneOffset.UTC));
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    if (Thread.currentThread().getName().equals("old-claim")) {
                        oldOptions.set(invocation.getArgument(1));
                        firstStarted.countDown();
                    } else {
                        currentOptions.set(invocation.getArgument(1));
                        currentStarted.countDown();
                    }
                    assertTrue(releaseExecutions.await(5, TimeUnit.SECONDS));
                    return result(true, "done");
                });
        YcExecutionJob first = claimedJob(1, null);
        YcExecutionJob reclaimed = claimedJob(2, null);
        reclaimed.setLeaseOwner(OWNER + ":reclaimed");
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, null, reclaimed, null);
        when(leases.renewOwnedLease(42L, first.getLeaseOwner(), NOW.plusSeconds(60), NOW))
                .thenAnswer(ignored -> {
                    assertEquals(1, worker.poll());
                    assertTrue(currentStarted.await(5, TimeUnit.SECONDS));
                    return false;
                });
        when(leases.renewOwnedLease(42L, reclaimed.getLeaseOwner(), NOW.plusSeconds(60), NOW))
                .thenReturn(true);
        try {
            assertEquals(1, worker.poll());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            assertEquals(0, worker.renewLeases());

            assertTrue(oldOptions.get().getCancellationSource().token().isCancelled());
            assertFalse(currentOptions.get().getCancellationSource().token().isCancelled());
            assertTrue(worker.activeExecutionTracked(42L));
            assertEquals(1, worker.renewLeases());
        } finally {
            worker.stopClaiming();
            releaseExecutions.countDown();
            for (Thread processor : processors) processor.join(5000);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oldExecutionCleanupAndLostCheckpointDoNotRemoveOrCancelReclaimedExecution(boolean currentStartsFirst)
            throws Exception {
        assertExecutionHandlesAreIsolated(currentStartsFirst, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shutdownCancelsEveryClaimWithoutLosingTheReclaimedExecutionHandle(boolean currentStartsFirst)
            throws Exception {
        assertExecutionHandlesAreIsolated(currentStartsFirst, true);
    }

    private void assertExecutionHandlesAreIsolated(boolean currentStartsFirst, boolean shutdown) throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        AtomicReference<YcExecuteOptions> currentOptions = new AtomicReference<>();
        AtomicReference<YcExecuteOptions> oldOptions = new AtomicReference<>();
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    if (Thread.currentThread().getName().equals("old-claim")) {
                        oldOptions.set(invocation.getArgument(1));
                        firstStarted.countDown();
                        assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                    } else {
                        currentOptions.set(invocation.getArgument(1));
                        secondStarted.countDown();
                        assertTrue(releaseSecond.await(5, TimeUnit.SECONDS));
                    }
                    return result(true, "done");
                });
        YcExecutionJob first = claimedJob(1, null);
        YcExecutionJob reclaimed = claimedJob(2, null);
        reclaimed.setLeaseOwner(OWNER + ":reclaimed");
        Thread firstThread = new Thread(() -> worker.process(first), "old-claim");
        Thread secondThread = new Thread(() -> worker.process(reclaimed), "current-claim");
        try {
            if (currentStartsFirst) {
                secondThread.start();
                assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
                firstThread.start();
                assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            } else {
                firstThread.start();
                assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
                secondThread.start();
                assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            }
            if (shutdown) {
                worker.stopClaiming();
                assertTrue(oldOptions.get().getCancellationSource().token().isCancelled());
                assertTrue(currentOptions.get().getCancellationSource().token().isCancelled());
                assertEquals("worker shutting down", oldOptions.get().getCancellationSource().token().reason());
                assertEquals("worker shutting down", currentOptions.get().getCancellationSource().token().reason());
            }
            releaseFirst.countDown();
            firstThread.join(5000);

            assertFalse(firstThread.isAlive());
            assertTrue(worker.activeExecutionTracked(42L));
            assertEquals(shutdown, currentOptions.get().getCancellationSource().token().isCancelled());
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            firstThread.join(5000);
            secondThread.join(5000);
        }
        assertFalse(worker.activeExecutionTracked(42L));
    }

    @Test
    void rejectedLocalSubmissionReturnsClaimedJobWithoutConsumingAttempt() {
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                command -> {
                    throw new RejectedExecutionException("full");
                },
                Clock.fixed(NOW, ZoneOffset.UTC));
        worker.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        YcExecutionJob job = claimedJob(1, codec.encryptResult(result(true, "done")));
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60))).thenReturn(job);
        when(leases.requeueRejectedClaim(
                42L, CLAIM_OWNER, NOW, ExecutionJobFailureStage.WORKER,
                "LOCAL_EXECUTOR_REJECTED", "local worker capacity rejected claimed job"))
                .thenReturn(true);

        assertEquals(0, worker.poll());
        assertFalse(worker.activeExecutionTracked(42L));

        verify(leases).requeueRejectedClaim(
                42L, CLAIM_OWNER, NOW, ExecutionJobFailureStage.WORKER,
                "LOCAL_EXECUTOR_REJECTED", "local worker capacity rejected claimed job");
        assertEquals(1, jobMetric("claimed"));
        assertEquals(1, jobMetric("retried"));
    }

    @Test
    void submissionFailureDoesNotAbortRemainingClaimsInPollRound() {
        Logger logger = (Logger) LoggerFactory.getLogger(AsyncExecutionWorker.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        AtomicInteger submissions = new AtomicInteger();
        List<Runnable> collected = new ArrayList<>();
        worker = new AsyncExecutionWorker(
                leases,
                recovery,
                codec,
                executeService,
                deliveries,
                properties,
                instanceId,
                command -> {
                    if (submissions.incrementAndGet() == 1) {
                        throw new IllegalStateException("executor broken");
                    }
                    collected.add(command);
                },
                Clock.fixed(NOW, ZoneOffset.UTC));
        worker.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        String resultCiphertext = codec.encryptResult(result(true, "done"));
        YcExecutionJob first = claimedJob(1, resultCiphertext);
        YcExecutionJob second = claimedJob(1, resultCiphertext);
        first.setExecId(41L);
        second.setExecId(42L);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, second)
                .thenReturn(null);

        Integer submitted = assertDoesNotThrow(() -> worker.poll());
        assertEquals(1, submitted);
        assertFalse(worker.activeExecutionTracked(41L));

        logger.detachAppender(appender);
        appender.stop();

        assertEquals(1, collected.size());
        verify(leases, times(3)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
        assertEquals(2, jobMetric("claimed"));
        List<ILoggingEvent> errors = appender.list.stream()
                .filter(event -> event.getLevel() == Level.ERROR)
                .toList();
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getFormattedMessage().contains("execId=41"));
        assertTrue(errors.get(0).getFormattedMessage().contains("traceId=trace-42"));
        assertNotNull(errors.get(0).getThrowableProxy());
    }

    @Test
    void executesThenCheckpointsBeforeEnqueuingCallback() {
        YcExecutionJob job = claimedJob(1, null);
        YcDebugResultVO result = result(true, "done");
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(result);
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW)))
                .thenReturn(true);

        worker.process(job);

        ArgumentCaptor<YcExecuteOptions> options =
                ArgumentCaptor.forClass(YcExecuteOptions.class);
        verify(executeService).execute(any(YcDebugRequest.class), options.capture());
        assertEquals(42L, options.getValue().getPreassignedExecId());
        assertEquals("trace-42", options.getValue().getPreassignedTraceId());
        assertEquals(Boolean.TRUE, options.getValue().getAsyncFlag());
        ArgumentCaptor<CallbackPayload> payload =
                ArgumentCaptor.forClass(CallbackPayload.class);
        InOrder order = inOrder(leases, deliveries);
        order.verify(leases).checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW));
        order.verify(deliveries).dispatch(
                eq(CallbackDeliverySource.ASYNC),
                any(),
                eq("/callbacks/result"),
                payload.capture(),
                eq(42L));
        order.verify(leases).finishOwned(
                42L, CLAIM_OWNER, SUCCEEDED, null, null, null, null, NOW);
        assertEquals(42L, payload.getValue().getExecId());
        assertEquals("trace-42", payload.getValue().getTraceId());
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 4})
    void checkpointedResultSkipsRuleExecutionWhenDeliveryIsEnqueued(int attempt) {
        YcExecutionJob job = claimedJob(attempt, codec.encryptResult(result(true, "done")));

        worker.process(job);

        verifyNoInteractions(executeService);
        verify(leases, never()).checkpointResult(any(), any(), any(), any());
        verify(deliveries).dispatch(
                eq(CallbackDeliverySource.ASYNC), any(), any(), any(), eq(42L));
        verify(leases).finishOwned(
                42L, CLAIM_OWNER, SUCCEEDED, null, null, null, null, NOW);
    }

    @Test
    void terminalLogWithoutCompleteCheckpointDoesNotExecuteOrCallback() {
        YcExecutionJob job = claimedJob(2, null);
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.indeterminate(
                        "complete encrypted execution result is missing"));
        worker.process(job);
        verifyNoInteractions(executeService, deliveries);
        verify(leases, never()).checkpointResult(any(), any(), any(), any());
        verify(leases).finishOwned(42L, CLAIM_OWNER, INDETERMINATE, EXECUTION,
                "EXECUTION_OUTCOME_INDETERMINATE",
                "complete encrypted execution result is missing", null, NOW);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void realFacadeCheckpointRecoversExactOutputOnANewWorkerWithoutReexecution(boolean terminalLogAvailable) {
        Map<String, Object> deep = Map.of("leaf", "visible");
        for (int depth = 0; depth < 12; depth++) deep = Map.of("nested", deep);
        Map<String, Object> output = Map.of("summary", Map.of("accessToken", "synthetic-value",
                "large", "x".repeat(70_000), "deep", deep,
                "price", new BigDecimal("0.12345678901234567890123456789")));
        var compiled = new CompiledChain("orders", "Orders", "5", null,
                List.of(new VariableDefinition("output.summary", "json", VariableDirection.OUTPUT,
                        false, null, MergePolicy.REJECT, null, "summary")), ExecutionLimits.defaults(), "hash-5");
        var lease = mock(RuntimeRegistryLease.class);
        when(lease.chain()).thenReturn(compiled);
        when(lease.identity()).thenReturn(new RegistryIdentity("orders", "5", "hash-5", 1L));
        var coordinator = mock(RuntimeRegistryCoordinator.class);
        when(coordinator.acquireDeployed("production", "orders")).thenReturn(lease);
        var runtime = mock(ChainRuntime.class);
        when(runtime.execute(any(), any(), any())).thenReturn(new ExecutionResult("trace-42", "orders", "5",
                ExecutionStatus.SUCCEEDED, output, null, List.of(), 3, false));
        var metadata = new YcChain();
        metadata.setId(1L);
        metadata.setChainName("orders");
        metadata.setEnable(1);
        metadata.setPublishedVersionNo(5);
        var chains = mock(YcChainMapper.class);
        when(chains.selectOne(any())).thenReturn(metadata);
        var logs = mock(YcExecLogMapper.class);
        when(logs.insert(any(YcExecLog.class))).thenReturn(1);
        var queue = mock(ExecutionFinalizationQueue.class);
        when(queue.reserve(any())).thenReturn(mock(ExecutionFinalizationQueue.Reservation.class));
        ObjectMapper json = new ObjectMapper();
        var facade = new DefaultPublishedChainExecutionFacade(coordinator, runtime, chains, logs,
                new DatabaseTraceSink(mock(YcExecStepMapper.class), json, new TraceWorkspaceProperties()), new InputContractValidator(json),
                new OutputContractProjector(), json, queue);
        ((DefaultPublishedChainExecutionFacade) facade).setAdmission(mockAdmission());
        ((DefaultPublishedChainExecutionFacade) facade).setReleases(org.mockito.Mockito.mock(com.yicore.engine.runtime.registry.ReleaseDependencies.class));
        var realService = new YcExecuteServiceImpl(facade);
        worker = new AsyncExecutionWorker(leases, recovery, codec, realService, deliveries,
                properties, instanceId, Runnable::run, Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob job = claimedJob(1, null);
        when(recovery.recover(42L, "trace-42")).thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW))).thenReturn(true);
        when(logs.updateById(any(YcExecLog.class))).thenAnswer(invocation -> {
            assertEquals(output, codec.decryptResult(job.getResultCiphertext()).getData());
            assertEquals("INCOMPLETE", codec.decryptResult(job.getResultCiphertext()).getTraceStatus());
            assertEquals("\"[TRUNCATED]\"", ((YcExecLog) invocation.getArgument(0)).getResponseJson());
            if (!terminalLogAvailable) throw new IllegalStateException("terminal log unavailable");
            return 1;
        });
        doThrow(new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED, "callback outbox unavailable"))
                .doNothing().when(deliveries).dispatch(eq(CallbackDeliverySource.ASYNC), any(), any(), any(), eq(42L));
        worker.process(job);
        assertEquals(terminalLogAvailable ? "COMPLETE" : "INCOMPLETE",
                codec.decryptResult(job.getResultCiphertext()).getTraceStatus());
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService, deliveries,
                properties, instanceId, Runnable::run, Clock.fixed(NOW, ZoneOffset.UTC));
        worker.process(claimedJob(2, job.getResultCiphertext()));
        verify(runtime, times(1)).execute(any(), any(), any());
        verifyNoInteractions(executeService);
        ArgumentCaptor<CallbackPayload> payload = ArgumentCaptor.forClass(CallbackPayload.class);
        verify(deliveries, times(2)).dispatch(eq(CallbackDeliverySource.ASYNC), any(), any(), payload.capture(), eq(42L));
        assertEquals(output, payload.getValue().getData());
        assertTrue(payload.getValue().getSuccess());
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

    @Test
    void preFinalizationCheckpointSurvivesServiceFailureWithoutReplacingBusinessResult() {
        YcExecutionJob job = claimedJob(1, null);
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW)))
                .thenReturn(true);
        Map<String, Object> deep = Map.of("leaf", "preserved");
        for (int level = 0; level < 12; level++) deep = Map.of("nested", deep);
        Map<String, Object> data = Map.of("accessToken", "synthetic-value", "large", "x".repeat(70_000), "deep", deep);
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    YcExecuteOptions options = invocation.getArgument(1);
                    options.getResultCheckpoint().accept(new com.yicore.engine.execute.YcExecuteResult(
                            "trace-42", 42L, "SUCCEEDED", true, 1L, "done", data, List.of(),
                            "orders", "5", "hash-5", "COMPLETE", 7L));
                    throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                            "finalization journal unavailable");
                });
        worker.process(job);
        assertEquals(data, codec.decryptResult(job.getResultCiphertext()).getData());
        assertEquals("INCOMPLETE", codec.decryptResult(job.getResultCiphertext()).getTraceStatus());
        verify(leases, times(1)).checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW));
        ArgumentCaptor<CallbackPayload> payload = ArgumentCaptor.forClass(CallbackPayload.class);
        verify(deliveries).dispatch(eq(CallbackDeliverySource.ASYNC), any(), any(), payload.capture(), eq(42L));
        assertEquals(data, payload.getValue().getData());
        assertTrue(payload.getValue().getSuccess());
        YcExecutionJob reclaimed = claimedJob(2, job.getResultCiphertext());
        worker.process(reclaimed);
        verify(executeService, times(1)).execute(any(YcDebugRequest.class), any(YcExecuteOptions.class));
        verify(deliveries, times(2)).dispatch(eq(CallbackDeliverySource.ASYNC), any(), any(), payload.capture(), eq(42L));
        assertEquals(data, payload.getValue().getData());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void leaseLostAfterCheckpointStopsTheOldOwnerBeforeCallback(boolean serviceThrows) {
        List<Runnable> submissions = new ArrayList<>();
        worker = new AsyncExecutionWorker(leases, recovery, codec, executeService,
                deliveries, properties, instanceId, submissions::add, Clock.fixed(NOW, ZoneOffset.UTC));
        YcExecutionJob job = claimedJob(1, null);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60))).thenReturn(job, null);
        when(recovery.recover(42L, "trace-42")).thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW))).thenReturn(true);
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    YcExecuteOptions options = invocation.getArgument(1);
                    options.getResultCheckpoint().accept(new com.yicore.engine.execute.YcExecuteResult(
                            "trace-42", 42L, "SUCCEEDED", true, 1L, "done", Map.of("complete", true),
                            List.of(), "orders", "5", "hash-5", "COMPLETE", 7L));
                    assertEquals(0, worker.renewLeases());
                    assertTrue(options.getCancellationSource().token().isCancelled());
                    if (serviceThrows) throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                            "log finalization failed after lease loss");
                    return result(true, "done");
                });
        assertEquals(1, worker.poll());
        submissions.get(0).run();
        verify(leases, times(1)).checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW));
        verifyNoInteractions(deliveries);
        verify(leases, never()).finishOwned(any(), any(), any(), any(), any(), any(), any(), any());
        assertFalse(worker.activeExecutionTracked(42L));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void optionalTraceStatusCheckpointFailureRetainsTheBusinessResultAndStopsIfLeaseIsLost(boolean leaseLost) {
        YcExecutionJob job = claimedJob(3, null);
        when(recovery.recover(42L, "trace-42")).thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        AtomicInteger saves = new AtomicInteger();
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW))).thenAnswer(invocation -> {
            if (saves.incrementAndGet() == 1) return true;
            if (leaseLost) return false;
            throw new org.springframework.dao.DataAccessResourceFailureException("metadata checkpoint unavailable");
        });
        AtomicReference<String> originalCheckpoint = new AtomicReference<>();
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    YcExecuteOptions options = invocation.getArgument(1);
                    options.getResultCheckpoint().accept(new com.yicore.engine.execute.YcExecuteResult(
                            "trace-42", 42L, "SUCCEEDED", true, 12L, "done", Map.of("ok", true),
                            List.of(), "orders", "5", "hash-5", "COMPLETE", 7L));
                    originalCheckpoint.set(job.getResultCiphertext());
                    return result(true, "done");
                });
        assertDoesNotThrow(() -> worker.process(job));
        assertEquals(originalCheckpoint.get(), job.getResultCiphertext());
        assertEquals("INCOMPLETE", codec.decryptResult(job.getResultCiphertext()).getTraceStatus());
        verify(leases, times(2)).checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW));
        if (leaseLost) {
            verifyNoInteractions(deliveries);
            verify(leases, never()).finishOwned(any(), any(), any(), any(), any(), any(), any(), any());
        } else {
            ArgumentCaptor<CallbackPayload> payload = ArgumentCaptor.forClass(CallbackPayload.class);
            verify(deliveries).dispatch(eq(CallbackDeliverySource.ASYNC), any(), any(), payload.capture(), eq(42L));
            assertEquals(Map.of("ok", true), payload.getValue().getData());
            assertTrue(payload.getValue().getSuccess());
            verify(leases).finishOwned(42L, CLAIM_OWNER, SUCCEEDED, null, null, null, null, NOW);
        }
    }

    @Test
    void databaseFailureDuringPreFinalizationCheckpointCannotBecomeAFabricatedBusinessFailure() {
        YcExecutionJob job = claimedJob(1, null);
        when(recovery.recover(42L, "trace-42")).thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("database unavailable"));
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> {
                    YcExecuteOptions options = invocation.getArgument(1);
                    options.getResultCheckpoint().accept(new com.yicore.engine.execute.YcExecuteResult(
                            "trace-42", 42L, "SUCCEEDED", true, 1L, "done", Map.of("complete", true),
                            List.of(), "orders", "5", "hash-5", "COMPLETE", 7L));
                    return result(true, "done");
                });
        worker.process(job);
        assertNull(job.getResultCiphertext());
        verify(leases, times(1)).checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW));
        verifyNoInteractions(deliveries);
        verify(leases).requeueOwned(eq(42L), eq(CLAIM_OWNER), any(), eq(EXECUTION),
                eq("PERSISTENCE_FAILED"), any());
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.indeterminate("complete result missing"));
        worker.process(claimedJob(2, null));
        verify(executeService, times(1)).execute(any(YcDebugRequest.class), any(YcExecuteOptions.class));
        verifyNoInteractions(deliveries);
    }

    @Test
    void unfinishedExecutionLogStopsInIndeterminateStateWithoutCallback() {
        YcExecutionJob job = claimedJob(2, null);
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.indeterminate(
                        "existing execution outcome is unknown"));
        when(leases.finishOwned(
                42L, CLAIM_OWNER, INDETERMINATE, EXECUTION,
                "EXECUTION_OUTCOME_INDETERMINATE",
                "existing execution outcome is unknown", null, NOW)).thenReturn(true);

        worker.process(job);

        verifyNoInteractions(executeService, deliveries);
        verify(leases, never()).checkpointResult(any(), any(), any(), any());
        verify(leases).finishOwned(
                42L, CLAIM_OWNER, INDETERMINATE, EXECUTION,
                "EXECUTION_OUTCOME_INDETERMINATE",
                "existing execution outcome is unknown", null, NOW);
        assertEquals(1, jobMetric("indeterminate"));
    }

    @Test
    void outboxFailureRequeuesAndSecondAttemptUsesCheckpoint() {
        YcExecutionJob job = claimedJob(1, null);
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(result(true, "done"));
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW)))
                .thenReturn(true);
        doThrow(new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, "outbox offline"))
                .doNothing()
                .when(deliveries).dispatch(
                        eq(CallbackDeliverySource.ASYNC), any(), any(), any(), eq(42L));
        when(leases.requeueOwned(
                42L, CLAIM_OWNER, NOW.plusSeconds(5), CALLBACK,
                "CALLBACK_OUTBOX_FAILED", "outbox offline"))
                .thenReturn(true);

        worker.process(job);
        job.setAttemptCount(2);
        worker.process(job);

        verify(leases).requeueOwned(
                42L, CLAIM_OWNER, NOW.plusSeconds(5), CALLBACK,
                "CALLBACK_OUTBOX_FAILED", "outbox offline");
        verify(executeService, times(1)).execute(
                any(YcDebugRequest.class), any(YcExecuteOptions.class));
        verify(leases, times(1)).checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW));
        verify(deliveries, times(2)).dispatch(
                eq(CallbackDeliverySource.ASYNC), any(), any(), any(), eq(42L));
        verify(leases).finishOwned(
                42L, CLAIM_OWNER, SUCCEEDED, null, null, null, null, NOW);
        assertEquals(1, jobMetric("retried"));
    }

    @Test
    void maximumAttemptCreatesOutboxDeadLetter() {
        YcExecutionJob job = claimedJob(3, codec.encryptResult(result(true, "done")));
        doThrow(new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, "outbox offline"))
                .when(deliveries).dispatch(
                        eq(CallbackDeliverySource.ASYNC), any(), any(), any(), eq(42L));
        when(leases.finishOwned(
                42L, CLAIM_OWNER, FAILED, CALLBACK,
                "CALLBACK_OUTBOX_RETRY_EXHAUSTED", "outbox offline", NOW, NOW))
                .thenReturn(true);

        worker.process(job);

        verify(leases).finishOwned(
                42L, CLAIM_OWNER, FAILED, CALLBACK,
                "CALLBACK_OUTBOX_RETRY_EXHAUSTED", "outbox offline", NOW, NOW);
        assertEquals(1, jobMetric("dead_lettered"));
        assertEquals(1, jobMetric("failed"));
    }

    @Test
    void deliveredBusinessFailureEndsFailedWithoutDeadLetter() {
        YcExecutionJob job = claimedJob(1, codec.encryptResult(result(false, "denied")));
        worker.process(job);

        verify(deliveries).dispatch(
                eq(CallbackDeliverySource.ASYNC), any(), any(), any(), eq(42L));
        verify(leases).finishOwned(
                42L, CLAIM_OWNER, FAILED, EXECUTION,
                "BUSINESS_FAILURE", "denied", null, NOW);
    }

    @Test
    void startupRecoveryRequeuesExpiredLeases() {
        when(leases.recoverExpired(NOW))
                .thenReturn(new AsyncExecutionLeaseService.RecoverySummary(2, 0, 0, 0));

        assertEquals(2, worker.recoverExpiredLeases());
        verify(leases).recoverExpired(NOW);
        verifyNoInteractions(executeService, deliveries);
        assertEquals(2, jobMetric("recovered"));
    }

    @Test
    void lostLeaseAfterCheckpointDoesNotEnqueueCallback() {
        YcExecutionJob job = claimedJob(1, null);
        when(recovery.recover(42L, "trace-42"))
                .thenReturn(AsyncExecutionRecoveryService.Recovery.none());
        when(executeService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(result(true, "done"));
        when(leases.checkpointResult(eq(42L), eq(CLAIM_OWNER), any(), eq(NOW)))
                .thenReturn(false);

        worker.process(job);

        verifyNoInteractions(deliveries);
        verify(leases, never()).finishOwned(
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void authenticatedNullPayloadOrCheckpointStopsWithoutBusinessOrCallback(boolean checkpoint) {
        String malformed = cipher.encrypt("null".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var job = claimedJob(1, checkpoint ? malformed : null);
        if (!checkpoint) job.setPayloadCiphertext(malformed);

        worker.process(job);

        verifyNoInteractions(recovery, executeService, deliveries);
        verify(leases).finishOwned(eq(42L), eq(CLAIM_OWNER), eq(FAILED),
                eq(ExecutionJobFailureStage.WORKER),
                eq(checkpoint ? "RESULT_DECRYPTION_FAILED" : "PAYLOAD_DECRYPTION_FAILED"),
                any(), eq(NOW), eq(NOW));
        verify(leases, never()).checkpointResult(any(), any(), any(), any());
        verify(leases, never()).requeueOwned(any(), any(), any(), any(), any(), any());
    }

    private YcExecutionJob claimedJob(int attemptCount, String resultCiphertext) {
        AsyncExecutionEnvelope envelope = new AsyncExecutionEnvelope(
                "orders",
                Map.of("orderId", "O1"),
                "request-1",
                "webhook:consumer-a:request-1",
                "/callbacks/result",
                "consumer-a",
                InteractionCryptoSuite.RSA_AES,
                "fingerprint-1",
                NOW.minusSeconds(60), null, null, 1L);
        YcExecutionJob job = new YcExecutionJob(); job.setTenantId(1L);
        job.setExecId(42L);
        job.setTraceId("trace-42");
        job.setConsumerCode("consumer-a");
        job.setChainName("orders");
        job.setPayloadCiphertext(codec.encryptEnvelope(envelope));
        job.setResultCiphertext(resultCiphertext);
        job.setStatus(ExecutionJobStatus.RUNNING.name());
        job.setAttemptCount(attemptCount);
        job.setMaxAttempts(3);
        job.setLeaseOwner(CLAIM_OWNER);
        job.setLeaseUntil(NOW.plusSeconds(60));
        return job;
    }

    private static YcDebugResultVO result(boolean success, String message) {
        YcDebugResultVO result = new YcDebugResultVO();
        result.setTraceId("trace-42");
        result.setChainCode("orders");
        result.setChainVersion("5");
        result.setCompiledHash("hash-5");
        result.setTraceStatus("COMPLETE");
        result.setExecutionStatus(success ? "SUCCEEDED" : "FAILED");
        result.setSuccess(success);
        result.setDurationMs(12L);
        result.setMessage(message);
        result.setData(Map.of("ok", success));
        return result;
    }

    private double jobMetric(String outcome) {
        return meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", outcome).counter().count();
    }
}
