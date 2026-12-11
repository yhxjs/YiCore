/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CallbackDeliveryServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-05T01:00:00Z");
    private static final String DELIVERY_KEY =
            "ec1f1e0a2f35c6fd44d34ff84f3d76c79e12fc90e1f175a38a447bd5effcdcbc";

    @Mock
    private YcCallbackDeliveryMapper mapper;
    @Mock
    private CallbackDeliveryLogMirror logMirror;

    private CallbackDeliveryPayloadCodec codec;
    private CallbackDeliveryService service;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        codec = new CallbackDeliveryPayloadCodec(
                objectMapper,
                new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(key)));
        service = new CallbackDeliveryService(
                mapper,
                codec,
                logMirror,
                new ExecutionProperties(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        meterRegistry = new SimpleMeterRegistry();
        service.setOperationalMetrics(new OperationalMetrics(meterRegistry));
    }

    @Test
    void enqueueIsTransactional() throws Exception {
        Method method = CallbackDeliveryService.class.getMethod(
                "enqueue",
                CallbackDeliverySource.class,
                com.yicore.engine.interaction.web.WebhookRequestContext.class,
                String.class,
                CallbackPayload.class,
                Long.class);

        assertNotNull(method.getAnnotation(Transactional.class));
    }

    @Test
    void persistsEncryptedPendingDeliveryWithStableKey() {
        when(mapper.insertPending(any(YcCallbackDelivery.class))).thenReturn(1);
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        YcCallbackDelivery result = service.enqueue(
                CallbackDeliverySource.SYNC,
                envelope.context(),
                envelope.callbackPath(),
                envelope.payload(),
                42L);

        ArgumentCaptor<YcCallbackDelivery> captor =
                ArgumentCaptor.forClass(YcCallbackDelivery.class);
        verify(mapper).insertPending(captor.capture());
        YcCallbackDelivery stored = captor.getValue();
        assertSame(stored, result);
        assertEquals("SYNC", stored.getSource());
        assertEquals("CHAIN_FINISHED", stored.getEventType());
        assertEquals("PENDING", stored.getStatus());
        assertEquals(0, stored.getAttemptCount());
        assertEquals(3, stored.getMaxAttempts());
        assertEquals(NOW, stored.getNextAttemptAt());
        assertEquals(DELIVERY_KEY, stored.getDeliveryKey());
        assertFalse(stored.getPayloadCiphertext().contains("trace-42"));
        assertEquals(envelope, codec.decrypt(stored.getPayloadCiphertext()));
        verify(logMirror).update(42L, 0, "PENDING");
        assertEquals(1, callbackMetric("sync", "accepted"));
    }

    @Test
    void returnsMatchingExistingDeliveryWithoutAnotherInsert() {
        YcCallbackDelivery existing = existing(DELIVERY_KEY);
        when(mapper.selectByExecution(42L, "CHAIN_FINISHED")).thenReturn(existing);
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        YcCallbackDelivery result = service.enqueue(
                CallbackDeliverySource.SYNC,
                envelope.context(),
                envelope.callbackPath(),
                envelope.payload(),
                42L);

        assertSame(existing, result);
        verify(mapper, never()).insertPending(any());
        assertNull(meterRegistry.find("yicore.callback.delivery.jobs")
                .tags("source", "sync", "outcome", "accepted").counter());
    }

    @Test
    void acceptsMatchingDeliveryCreatedByUniqueKeyRace() {
        YcCallbackDelivery existing = existing(DELIVERY_KEY);
        when(mapper.selectByExecutionCurrent(42L, "CHAIN_FINISHED"))
                .thenReturn(existing);
        when(mapper.insertPending(any(YcCallbackDelivery.class)))
                .thenThrow(new DuplicateKeyException("race"));
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        YcCallbackDelivery result = service.enqueue(
                CallbackDeliverySource.SYNC,
                envelope.context(),
                envelope.callbackPath(),
                envelope.payload(),
                42L);

        assertSame(existing, result);
        verify(mapper).selectByExecution(42L, "CHAIN_FINISHED");
        verify(mapper).selectByExecutionCurrent(42L, "CHAIN_FINISHED");
        verify(logMirror, never()).update(any(), org.mockito.ArgumentMatchers.anyInt(), anyString());
        assertNull(meterRegistry.find("yicore.callback.delivery.jobs")
                .tags("source", "sync", "outcome", "accepted").counter());
    }

    @Test
    void rejectsConflictingWinnerInsteadOfReturningAnotherConsumersDelivery() {
        when(mapper.insertPending(any(YcCallbackDelivery.class)))
                .thenThrow(new DuplicateKeyException("race"));
        when(mapper.selectByExecutionCurrent(42L, "CHAIN_FINISHED"))
                .thenReturn(existing("different"));
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(CallbackDeliverySource.SYNC, envelope.context(),
                        envelope.callbackPath(), envelope.payload(), 42L));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    @Test
    void failsClosedWhenNoWinnerExistsAfterUniqueKeyConflict() {
        when(mapper.insertPending(any(YcCallbackDelivery.class)))
                .thenThrow(new DuplicateKeyException("race"));
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> service.enqueue(CallbackDeliverySource.SYNC, envelope.context(),
                        envelope.callbackPath(), envelope.payload(), 42L));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
        verify(mapper).selectByExecutionCurrent(42L, "CHAIN_FINISHED");
    }

    @Test
    void rejectsExistingExecutionWithMismatchedDeliveryKey() {
        when(mapper.selectByExecution(42L, "CHAIN_FINISHED"))
                .thenReturn(existing("different"));
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> service.enqueue(
                        CallbackDeliverySource.SYNC,
                        envelope.context(),
                        envelope.callbackPath(),
                        envelope.payload(),
                        42L));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    @Test
    void databaseFailureFailsClosed() {
        when(mapper.selectByExecution(42L, "CHAIN_FINISHED"))
                .thenThrow(new DataAccessResourceFailureException("offline"));
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> service.enqueue(
                        CallbackDeliverySource.SYNC,
                        envelope.context(),
                        envelope.callbackPath(),
                        envelope.payload(),
                        42L));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    @Test
    void rejectsPayloadWhoseExecutionIdDoesNotMatch() {
        CallbackDeliveryEnvelope envelope = CallbackDeliveryPayloadCodecTest.envelope();

        assertThrows(IllegalArgumentException.class,
                () -> service.enqueue(
                        CallbackDeliverySource.SYNC,
                        envelope.context(),
                        envelope.callbackPath(),
                        envelope.payload(),
                        43L));
        verify(mapper, never()).selectByExecution(any(), anyString());
    }

    @Test
    void logMirrorSwallowsPersistenceFailure() {
        YcExecLogMapper execLogs = org.mockito.Mockito.mock(YcExecLogMapper.class);
        when(execLogs.updateById(any(YcExecLog.class)))
                .thenThrow(new DataAccessResourceFailureException("offline"));

        assertDoesNotThrow(() -> new CallbackDeliveryLogMirror(execLogs)
                .update(42L, 1, "PENDING"));
    }

    private static YcCallbackDelivery existing(String deliveryKey) {
        YcCallbackDelivery delivery = new YcCallbackDelivery();
        delivery.setDeliveryId(100L);
        delivery.setExecId(42L);
        delivery.setDeliveryKey(deliveryKey);
        delivery.setStatus("PENDING");
        delivery.setAttemptCount(0);
        delivery.setMaxAttempts(3);
        delivery.setNextAttemptAt(NOW);
        delivery.setCreateTime(NOW);
        delivery.setUpdateTime(NOW);
        return delivery;
    }

    private double callbackMetric(String source, String outcome) {
        return meterRegistry.get("yicore.callback.delivery.jobs")
                .tags("source", source, "outcome", outcome)
                .counter().count();
    }
}
