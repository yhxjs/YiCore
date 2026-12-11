/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class AsyncExecutionJobServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-05T01:00:00Z");
    private static final String STORAGE_KEY = "f".repeat(64);

    @Mock
    private YcExecutionJobMapper mapper;

    private AsyncExecutionPayloadCodec codec;
    private ExecutionProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private AsyncExecutionJobService service;
    private com.yicore.engine.execute.InMemoryYcIdempotencyStore idempotencyStore;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        codec = new AsyncExecutionPayloadCodec(
                objectMapper,
                new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(key)));
        properties = new ExecutionProperties();
        meterRegistry = new SimpleMeterRegistry();
        idempotencyStore = new com.yicore.engine.execute.InMemoryYcIdempotencyStore();
        service = new AsyncExecutionJobService(
                mapper,
                codec,
                properties,
                idempotencyStore,
                Clock.fixed(NOW, ZoneOffset.UTC));
        var admission = org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
        org.mockito.Mockito.lenient().when(admission.publishedVersion(org.mockito.ArgumentMatchers.anyString())).thenReturn(new com.yicore.engine.security.ExecutionAdmission.Version("1", "hash-1"));
        org.mockito.Mockito.lenient().when(admission.deployedVersion(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new com.yicore.engine.security.ExecutionAdmission.Deployment("1", "hash-1"));
        service.setAdmission(admission);
        service.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        lenient().when(mapper.lockAdmission()).thenReturn(1);
    }

    @Test
    void rejectsNewJobsWhenGlobalPendingCapacityIsFull() {
        when(mapper.countPendingForAdmission()).thenReturn(10000L);

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(envelope("request-1")));

        assertEquals("EXECUTION_CAPACITY_EXCEEDED", failure.code().name());
        verify(mapper, never()).insertQueued(any());
        assertEquals(1, meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", "rejected").counter().count());
    }

    @Test
    void rejectsAnAlreadyReservedSynchronousKey() {
        var pending = new com.yicore.engine.execute.IdempotencyRecord();
        pending.setExecId(123L);
        pending.setStatus("ACCEPTED");
        assertTrue(idempotencyStore.tryBegin(STORAGE_KEY, pending, java.time.Duration.ofHours(1)));
        org.mockito.Mockito.lenient().when(mapper.insertQueued(any())).thenReturn(1);

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(envelope("request-1")));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
        verify(mapper, never()).insertQueued(any());
    }

    @Test
    void rejectsNewJobsWhenConsumerPendingCapacityIsFull() {
        when(mapper.countConsumerPendingForAdmission("consumer-a")).thenReturn(1000L);

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(envelope("request-1")));

        assertEquals("EXECUTION_CAPACITY_EXCEEDED", failure.code().name());
        verify(mapper, never()).insertQueued(any());
    }

    @Test
    void rechecksCommittedIdempotentWinnerBeforeRejectingAtCapacity() {
        when(mapper.selectByDedupKeyCurrent(STORAGE_KEY)).thenReturn(existingJob());

        AsyncExecutionJobView result = service.enqueue(envelope("request-1"));

        assertTrue(result.idempotentReplay());
        verify(mapper, never()).countPendingForAdmission();
        verify(mapper, never()).insertQueued(any());
    }

    @Test
    void missingAdmissionMutexFailsClosed() {
        when(mapper.lockAdmission()).thenReturn(null);

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(envelope(null)));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
        verify(mapper, never()).insertQueued(any());
    }

    @Test
    void enqueueIsTransactional() throws Exception {
        Method method = AsyncExecutionJobService.class.getMethod(
                "enqueue", AsyncExecutionEnvelope.class);

        assertNotNull(method.getAnnotation(Transactional.class));
    }

    @Test
    void persistsEncryptedQueuedJobBeforeReturningAccepted() {
        when(mapper.insertQueued(any(YcExecutionJob.class))).thenReturn(1);

        AsyncExecutionJobView view = service.enqueue(envelope("request-1"));

        ArgumentCaptor<YcExecutionJob> captor =
                ArgumentCaptor.forClass(YcExecutionJob.class);
        verify(mapper).insertQueued(captor.capture());
        YcExecutionJob stored = captor.getValue();
        assertEquals(ExecutionJobStatus.QUEUED.name(), stored.getStatus());
        assertEquals(0, stored.getAttemptCount());
        assertEquals(3, stored.getMaxAttempts());
        assertEquals(NOW, stored.getNextAttemptAt());
        assertEquals(STORAGE_KEY, stored.getDedupKey());
        assertFalse(stored.getPayloadCiphertext().contains("orderId"));
        assertEquals(stored.getExecId(), view.execId());
        assertEquals(stored.getTraceId(), view.traceId());
        assertEquals(ExecutionJobStatus.QUEUED, view.status());
        assertFalse(view.idempotentReplay());
        assertEquals(1, meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", "accepted").counter().count());
    }

    @Test
    void sameConsumerIdempotencyKeyReplaysExistingJob() {
        YcExecutionJob existing = existingJob();
        when(mapper.selectByDedupKey(anyString())).thenReturn(existing);

        AsyncExecutionJobView view = service.enqueue(envelope("request-1"));

        assertEquals(existing.getExecId(), view.execId());
        assertEquals(ExecutionJobStatus.RUNNING, view.status());
        assertTrue(view.idempotentReplay());
        verify(mapper, never()).insertQueued(any());
        assertEquals(0, meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", "accepted").counter().count());
    }

    @Test
    void requestWithoutIdempotencyKeyCreatesJobWithoutDedupDigest() {
        when(mapper.insertQueued(any(YcExecutionJob.class))).thenReturn(1);

        service.enqueue(envelope(null));

        ArgumentCaptor<YcExecutionJob> captor =
                ArgumentCaptor.forClass(YcExecutionJob.class);
        verify(mapper).insertQueued(captor.capture());
        assertNull(captor.getValue().getDedupKey());
        verify(mapper, never()).selectByDedupKey(anyString());
    }

    @Test
    void duplicateInsertReplaysTheWinnerUsingACurrentRead() {
        YcExecutionJob winner = existingJob();
        when(mapper.insertQueued(any())).thenThrow(new DuplicateKeyException("competing insert"));
        when(mapper.selectByDedupKeyCurrent(STORAGE_KEY)).thenReturn(null, winner);

        AsyncExecutionJobView view = service.enqueue(envelope("request-1"));

        assertEquals(winner.getExecId(), view.execId());
        assertTrue(view.idempotentReplay());
        assertEquals(0, meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", "accepted").counter().count());
    }

    @Test
    void databaseFailureFailsClosed() {
        when(mapper.insertQueued(any(YcExecutionJob.class)))
                .thenThrow(new DataAccessResourceFailureException("offline"));

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> service.enqueue(envelope("request-1")));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    private static AsyncExecutionEnvelope envelope(String idempotencyKey) {
        return new AsyncExecutionEnvelope(
                "orders",
                Map.of("orderId", "O1"),
                idempotencyKey,
                idempotencyKey == null ? null : STORAGE_KEY,
                "/callbacks/result",
                "consumer-a",
                InteractionCryptoSuite.RSA_AES,
                "fingerprint-1",
                NOW, null, null, 1L);
    }

    private static YcExecutionJob existingJob() {
        YcExecutionJob job = new YcExecutionJob(); job.setTenantId(1L);
        job.setExecId(42L);
        job.setTraceId("trace-existing");
        job.setStatus(ExecutionJobStatus.RUNNING.name());
        job.setAttemptCount(1);
        job.setMaxAttempts(3);
        job.setNextAttemptAt(NOW);
        job.setCreateTime(NOW);
        return job;
    }
}
