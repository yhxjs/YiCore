/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.domain.dto.YcDebugRequest;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.vo.YcBizExecuteResultVO;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.job.AsyncExecutionEnvelope;
import com.yicore.engine.execute.job.AsyncExecutionJobService;
import com.yicore.engine.execute.job.AsyncExecutionJobView;
import com.yicore.engine.execute.job.ExecutionJobStatus;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.service.YcExecuteService;
import com.yicore.engine.service.impl.YcBizExecuteServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class YcBizExecuteServiceTest {

    private static final String CHAIN = "orderChain";
    private static final String SAME_ORDER_STORAGE_KEY =
            "49745c8b1d6ef7debdcc0ff50734db3f945a4a0af797f4736272add0525f4c43";

    @Mock
    private YcExecuteService ycExecuteService;

    @Mock
    private EncryptedWebhookCallbackDispatcher callbackDispatcher;

    @Mock
    private AsyncExecutionJobService asyncJobService;

    private InMemoryYcIdempotencyStore store;
    private ExecutionProperties properties;
    private YcBizExecuteServiceImpl service;

    @BeforeEach
    void setUp() {
        store = new InMemoryYcIdempotencyStore();
        properties = new ExecutionProperties();
        service = new YcBizExecuteServiceImpl(
                ycExecuteService, store, callbackDispatcher, properties, asyncJobService);
        service.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
    }

    @Test
    void synchronousWebhookReturnsExecutionResult() {
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-s1"));

        YcBizExecuteResultVO result = service.runWebhook(baseRequest(), context("consumer-a"));

        assertEquals(YcBizExecuteResultVO.SUCCESS, result.getStatus());
        assertEquals(Boolean.TRUE, result.getSuccess());
        assertEquals("trace-s1", result.getTraceId());
        assertEquals("5", result.getChainVersion());
        assertEquals("hash-5", result.getCompiledHash());
        assertEquals("COMPLETE", result.getTraceStatus());
        assertEquals(Boolean.FALSE, result.getIdempotentReplay());
        verifyNoInteractions(callbackDispatcher);
    }

    @Test
    void crossModeConflictCannotBeBypassedByFailOpen() {
        properties.getIdempotency().setFailOpen(true);
        YcIdempotencyStore guarded = mock(YcIdempotencyStore.class);
        var conflict = new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION, "mode conflict");
        when(guarded.tryBegin(anyString(), any(), any())).thenThrow(conflict);
        var guardedService = new YcBizExecuteServiceImpl(
                ycExecuteService, guarded, callbackDispatcher, properties, asyncJobService);
        guardedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        var request = baseRequest();
        request.setIdempotencyKey("same-order");

        assertSame(conflict, assertThrows(EnginePlatformException.class,
                () -> guardedService.runWebhook(request, context("consumer-a"))));
        verifyNoInteractions(ycExecuteService, callbackDispatcher, asyncJobService);
    }

    @Test
    void synchronousFailureIsReturnedWithoutThrowing() {
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(failRaw("trace-f1", "链节点失败"));

        YcBizExecuteResultVO result = assertDoesNotThrow(
                () -> service.runWebhook(baseRequest(), context("consumer-a")));

        assertEquals(YcBizExecuteResultVO.FAILED, result.getStatus());
        assertEquals(Boolean.FALSE, result.getSuccess());
        assertEquals("链节点失败", result.getMessage());
    }

    @Test
    void synchronousCallbackIsPersistedBeforeIdempotencyCompletion() {
        YcIdempotencyStore orderedStore = mock(YcIdempotencyStore.class);
        String storageKey = SAME_ORDER_STORAGE_KEY;
        when(orderedStore.get(storageKey)).thenReturn(null);
        when(orderedStore.tryBegin(eq(storageKey), any(IdempotencyRecord.class), any()))
                .thenReturn(true);
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        YcBizExecuteServiceImpl orderedService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                orderedStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        orderedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        WebhookRequestContext context = context("consumer-a");
        YcWebhookExecuteRequest request = baseRequest();
        request.setCallbackPath("/result");
        request.setIdempotencyKey("same-order");

        orderedService.runWebhook(request, context);

        InOrder order = inOrder(callbackDispatcher, orderedStore);
        order.verify(callbackDispatcher).dispatch(
                eq(CallbackDeliverySource.SYNC),
                eq(context),
                eq("/result"),
                any(CallbackPayload.class),
                anyLong());
        order.verify(orderedStore).complete(
                eq(storageKey), any(IdempotencyRecord.class), any());
    }

    @Test
    void synchronousCallbackPersistenceFailureKeepsReservation() {
        YcIdempotencyStore failingStore = mock(YcIdempotencyStore.class);
        String storageKey = SAME_ORDER_STORAGE_KEY;
        when(failingStore.get(storageKey)).thenReturn(null);
        when(failingStore.tryBegin(eq(storageKey), any(IdempotencyRecord.class), any()))
                .thenReturn(true);
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        EnginePlatformException persistenceFailure = new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, "outbox unavailable");
        doThrow(persistenceFailure).when(callbackDispatcher).dispatch(
                eq(CallbackDeliverySource.SYNC),
                any(WebhookRequestContext.class),
                eq("/result"),
                any(CallbackPayload.class),
                anyLong());
        YcBizExecuteServiceImpl failingService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                failingStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        failingService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setCallbackPath("/result");
        request.setIdempotencyKey("same-order");

        EnginePlatformException thrown = assertThrows(
                EnginePlatformException.class,
                () -> failingService.runWebhook(request, context("consumer-a")));

        assertSame(persistenceFailure, thrown);
        verify(failingStore, never()).remove(storageKey);
    }

    @Test
    void idempotencyCompletionFailureIsFailClosedAndKeepsReservation() {
        YcIdempotencyStore failingStore = mock(YcIdempotencyStore.class);
        String storageKey = SAME_ORDER_STORAGE_KEY;
        when(failingStore.get(storageKey)).thenReturn(null);
        when(failingStore.tryBegin(eq(storageKey), any(IdempotencyRecord.class), any()))
                .thenReturn(true);
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        YcIdempotencyStoreException completionFailure = new YcIdempotencyStoreException(
                "complete failed", new IllegalStateException("redis unavailable"));
        doThrow(completionFailure).when(failingStore)
                .complete(eq(storageKey), any(IdempotencyRecord.class), any());
        YcBizExecuteServiceImpl failingService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                failingStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        failingService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        EnginePlatformException thrown = assertThrows(
                EnginePlatformException.class,
                () -> failingService.runWebhook(request, context("consumer-a")));

        assertEquals(EngineErrorCode.REGISTRY_UNAVAILABLE, thrown.code());
        assertSame(completionFailure, thrown.getCause());
        verify(failingStore, never()).remove(storageKey);
    }

    @Test
    void idempotencyCompletionFailureCanExplicitlyFailOpenWithoutCleanup() {
        properties.getIdempotency().setFailOpen(true);
        YcIdempotencyStore failingStore = mock(YcIdempotencyStore.class);
        String storageKey = SAME_ORDER_STORAGE_KEY;
        when(failingStore.get(storageKey)).thenReturn(null);
        when(failingStore.tryBegin(eq(storageKey), any(IdempotencyRecord.class), any()))
                .thenReturn(true);
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        doThrow(new YcIdempotencyStoreException(
                "complete failed", new IllegalStateException("redis unavailable")))
                .when(failingStore)
                .complete(eq(storageKey), any(IdempotencyRecord.class), any());
        YcBizExecuteServiceImpl failingService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                failingStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        failingService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        YcBizExecuteResultVO result =
                failingService.runWebhook(request, context("consumer-a"));

        assertEquals(YcBizExecuteResultVO.SUCCESS, result.getStatus());
        assertTrue(Boolean.TRUE.equals(result.getIdempotencyBypassed()));
        verify(failingStore, never()).remove(storageKey);
    }

    @Test
    void callbackPersistenceFailureDoesNotExecuteBusinessAgainOnRetry() {
        YcIdempotencyStore failingStore = spy(new InMemoryYcIdempotencyStore());
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        EnginePlatformException persistenceFailure = new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, "outbox unavailable");
        doThrow(persistenceFailure).when(callbackDispatcher).dispatch(
                eq(CallbackDeliverySource.SYNC),
                any(WebhookRequestContext.class),
                eq("/result"),
                any(CallbackPayload.class),
                anyLong());
        YcBizExecuteServiceImpl failingService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                failingStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        failingService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setCallbackPath("/result");
        request.setIdempotencyKey("same-order");

        EnginePlatformException thrown = assertThrows(
                EnginePlatformException.class,
                () -> failingService.runWebhook(request, context("consumer-a")));

        assertSame(persistenceFailure, thrown);
        YcBizExecuteServiceImpl restartedService = new YcBizExecuteServiceImpl(
                ycExecuteService, failingStore, callbackDispatcher, properties, asyncJobService);
        restartedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcBizExecuteResultVO replay = restartedService.runWebhook(request, context("consumer-a"));
        assertTrue(replay.getIdempotentReplay());
        assertEquals(YcBizExecuteResultVO.INDETERMINATE, replay.getStatus());
        verify(ycExecuteService, times(1)).execute(any(), any());
        verify(failingStore, never()).remove(anyString());
    }

    @Test
    void completionFailureDoesNotExecuteBusinessAgainOnRetry() {
        YcIdempotencyStore failingStore = spy(new InMemoryYcIdempotencyStore());
        YcIdempotencyStoreException completionFailure = new YcIdempotencyStoreException(
                "complete failed", new IllegalStateException("redis unavailable"));
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        doThrow(completionFailure).when(failingStore)
                .complete(eq(SAME_ORDER_STORAGE_KEY), any(IdempotencyRecord.class), any());
        YcBizExecuteServiceImpl failingService = new YcBizExecuteServiceImpl(
                ycExecuteService, failingStore, callbackDispatcher, properties, asyncJobService);
        failingService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        EnginePlatformException thrown = assertThrows(EnginePlatformException.class,
                () -> failingService.runWebhook(request, context("consumer-a")));
        assertSame(completionFailure, thrown.getCause());
        YcBizExecuteServiceImpl restartedService = new YcBizExecuteServiceImpl(
                ycExecuteService, failingStore, callbackDispatcher, properties, asyncJobService);
        restartedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcBizExecuteResultVO replay = restartedService.runWebhook(request, context("consumer-a"));

        assertTrue(replay.getIdempotentReplay());
        assertEquals(YcBizExecuteResultVO.ACCEPTED, replay.getStatus());
        verify(ycExecuteService, times(1)).execute(any(), any());
        verify(failingStore, never()).remove(anyString());
    }

    @Test
    void unknownExecutionPhaseKeepsReservationWithoutInferringFromErrorCode() {
        YcIdempotencyStore guardedStore = spy(new InMemoryYcIdempotencyStore());
        EnginePlatformException original = new EnginePlatformException(
                EngineErrorCode.INVALID_REQUEST, "failure after an unknown execution stage");
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenThrow(original);
        YcBizExecuteServiceImpl guardedService = new YcBizExecuteServiceImpl(
                ycExecuteService, guardedStore, callbackDispatcher, properties, asyncJobService);
        guardedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        assertSame(original, assertThrows(EnginePlatformException.class,
                () -> guardedService.runWebhook(request, context("consumer-a"))));
        YcBizExecuteResultVO replay = guardedService.runWebhook(request, context("consumer-a"));

        assertEquals(YcBizExecuteResultVO.ACCEPTED, replay.getStatus());
        assertTrue(replay.getIdempotentReplay());
        verify(ycExecuteService, times(1)).execute(any(), any());
        verify(guardedStore, never()).complete(anyString(), any(), any());
        verify(guardedStore, never()).remove(anyString());
    }

    @Test
    void callbackAndResultPersistenceFailureStillKeepsReservation() {
        YcIdempotencyStore failingStore = spy(new InMemoryYcIdempotencyStore());
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-sync"));
        EnginePlatformException callbackFailure = new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, "outbox unavailable");
        YcIdempotencyStoreException completionFailure = new YcIdempotencyStoreException(
                "complete failed", new IllegalStateException("redis unavailable"));
        doThrow(callbackFailure).when(callbackDispatcher).dispatch(
                eq(CallbackDeliverySource.SYNC), any(WebhookRequestContext.class),
                eq("/result"), any(CallbackPayload.class), anyLong());
        doThrow(completionFailure).when(failingStore)
                .complete(eq(SAME_ORDER_STORAGE_KEY), any(IdempotencyRecord.class), any());
        YcBizExecuteServiceImpl failingService = new YcBizExecuteServiceImpl(
                ycExecuteService, failingStore, callbackDispatcher, properties, asyncJobService);
        failingService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setCallbackPath("/result");
        request.setIdempotencyKey("same-order");

        EnginePlatformException thrown = assertThrows(EnginePlatformException.class,
                () -> failingService.runWebhook(request, context("consumer-a")));
        assertSame(callbackFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(completionFailure, thrown.getSuppressed()[0]);
        YcBizExecuteServiceImpl restartedService = new YcBizExecuteServiceImpl(
                ycExecuteService, failingStore, callbackDispatcher, properties, asyncJobService);
        restartedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcBizExecuteResultVO replay = restartedService.runWebhook(request, context("consumer-a"));

        assertTrue(replay.getIdempotentReplay());
        assertEquals(YcBizExecuteResultVO.ACCEPTED, replay.getStatus());
        verify(ycExecuteService, times(1)).execute(any(), any());
        verify(failingStore, never()).remove(anyString());
    }

    @Test
    void asynchronousWebhookRequiresCallbackPath() {
        YcWebhookExecuteRequest request = baseRequest();
        request.setAsync(true);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> service.runWebhook(request, context("consumer-a")));

        assertEquals(EngineErrorCode.INVALID_REQUEST, failure.code());
        assertTrue(failure.getMessage().contains("callbackPath"));
        verifyNoInteractions(ycExecuteService);
    }

    @Test
    void callerCannotSupplyAbsoluteCallbackUrlAsPath() {
        YcWebhookExecuteRequest request = baseRequest();
        request.setCallbackPath("https://attacker.example/result");

        assertThrows(
                EnginePlatformException.class,
                () -> service.runWebhook(request, context("consumer-a")));

        verifyNoInteractions(ycExecuteService, callbackDispatcher);
    }

    @Test
    void idempotencyKeyIsIsolatedByConsumer() {
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenAnswer(invocation -> successRaw(
                        invocation.<YcExecuteOptions>getArgument(1).getPreassignedTraceId()));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        YcBizExecuteResultVO firstA = service.runWebhook(request, context("consumer-a"));
        YcBizExecuteResultVO firstB = service.runWebhook(request, context("consumer-b"));
        YcBizExecuteResultVO replayA = service.runWebhook(request, context("consumer-a"));

        assertFalse(firstA.getIdempotentReplay());
        assertFalse(firstB.getIdempotentReplay());
        assertTrue(replayA.getIdempotentReplay());
        assertEquals(firstA.getExecId(), replayA.getExecId());
        verify(ycExecuteService, times(2))
                .execute(any(YcDebugRequest.class), any(YcExecuteOptions.class));
    }

    @Test
    void synchronousIdempotencyUsesFixedStorageDigest() {
        when(ycExecuteService.execute(any(YcDebugRequest.class), any(YcExecuteOptions.class)))
                .thenReturn(successRaw("trace-digest"));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        service.runWebhook(request, context("consumer-a"));

        ArgumentCaptor<YcExecuteOptions> options =
                ArgumentCaptor.forClass(YcExecuteOptions.class);
        verify(ycExecuteService).execute(any(YcDebugRequest.class), options.capture());
        assertEquals(SAME_ORDER_STORAGE_KEY, options.getValue().getIdempotencyKey());
    }

    @Test
    void asyncExecutionPersistsTrustedEnvelopeWithoutExecutingInRequestThread() {
        when(asyncJobService.enqueue(any(AsyncExecutionEnvelope.class)))
                .thenReturn(new AsyncExecutionJobView(
                        123L, "trace-async", ExecutionJobStatus.QUEUED,
                        null, null, "已受理", false));
        WebhookRequestContext context = context("consumer-a");
        YcWebhookExecuteRequest request = baseRequest();
        request.setAsync(true);
        request.setCallbackPath("/hooks/yicore/result");
        request.setIdempotencyKey("same-order");

        YcBizExecuteResultVO accepted = service.runWebhook(request, context);

        assertEquals(YcBizExecuteResultVO.ACCEPTED, accepted.getStatus());
        assertNull(accepted.getSuccess());
        assertEquals("trace-async", accepted.getTraceId());
        assertEquals("123", accepted.getExecId());

        ArgumentCaptor<AsyncExecutionEnvelope> envelope =
                ArgumentCaptor.forClass(AsyncExecutionEnvelope.class);
        verify(asyncJobService).enqueue(envelope.capture());
        assertEquals(CHAIN, envelope.getValue().chainName());
        assertEquals("consumer-a", envelope.getValue().consumerCode());
        assertEquals("same-order", envelope.getValue().rawIdempotencyKey());
        assertEquals(SAME_ORDER_STORAGE_KEY,
                envelope.getValue().storageIdempotencyKey());
        assertEquals("/hooks/yicore/result", envelope.getValue().callbackPath());
        verifyNoInteractions(ycExecuteService, callbackDispatcher);
    }

    @Test
    void asyncPersistenceFailureDoesNotReturnAccepted() {
        when(asyncJobService.enqueue(any(AsyncExecutionEnvelope.class)))
                .thenThrow(new EnginePlatformException(
                        EngineErrorCode.PERSISTENCE_FAILED, "outbox unavailable"));
        YcWebhookExecuteRequest request = baseRequest();
        request.setAsync(true);
        request.setCallbackPath("/hooks/yicore/result");

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> service.runWebhook(request, context("consumer-a")));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
        verifyNoInteractions(ycExecuteService, callbackDispatcher);
    }

    @Test
    void idempotencyDefaultsToFailClosed() {
        assertFalse(new ExecutionProperties().getIdempotency().isFailOpen());
    }

    @Test
    void idempotencyStorageFailureDoesNotExecuteRules() {
        YcIdempotencyStore unavailableStore = mock(YcIdempotencyStore.class);
        when(unavailableStore.get(SAME_ORDER_STORAGE_KEY))
                .thenThrow(new IllegalStateException("redis unavailable"));
        YcBizExecuteServiceImpl guardedService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                unavailableStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        guardedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> guardedService.runWebhook(request, context("consumer-a")));

        assertEquals(EngineErrorCode.REGISTRY_UNAVAILABLE, failure.code());
        verifyNoInteractions(ycExecuteService);
    }

    @Test
    void vanishedReservationDoesNotFailOpen() {
        properties.getIdempotency().setFailOpen(true);
        YcIdempotencyStore racingStore = mock(YcIdempotencyStore.class);
        when(racingStore.get(anyString())).thenReturn(null);
        when(racingStore.tryBegin(anyString(), any(IdempotencyRecord.class), any()))
                .thenReturn(false);
        YcBizExecuteServiceImpl guardedService = new YcBizExecuteServiceImpl(
                ycExecuteService,
                racingStore,
                callbackDispatcher,
                properties,
                asyncJobService);
        guardedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        YcWebhookExecuteRequest request = baseRequest();
        request.setIdempotencyKey("same-order");

        assertThrows(
                EnginePlatformException.class,
                () -> guardedService.runWebhook(request, context("consumer-a")));
        verify(ycExecuteService, never()).execute(any(), any());
    }

    @Test
    void missingReplayStatusIsRejectedWithoutExecutingEvenWhenFailOpenIsEnabled() {
        properties.getIdempotency().setFailOpen(true);
        var request = baseRequest();
        request.setIdempotencyKey("same-order");

        for (String status : new String[] { null, "", " " }) {
            store.remove(SAME_ORDER_STORAGE_KEY);
            var malformed = new IdempotencyRecord();
            malformed.setTraceId("trace-existing");
            malformed.setExecId(91L);
            malformed.setStatus(status);
            assertTrue(store.tryBegin(SAME_ORDER_STORAGE_KEY, malformed, java.time.Duration.ofHours(1)));

            var failure = assertThrows(EnginePlatformException.class,
                    () -> service.runWebhook(request, context("consumer-a")));

            assertEquals(EngineErrorCode.REGISTRY_UNAVAILABLE, failure.code());
            assertEquals(malformed, store.get(SAME_ORDER_STORAGE_KEY));
        }
        verifyNoInteractions(ycExecuteService, callbackDispatcher, asyncJobService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void malformedRedisSnapshotCannotFailOpenThroughProductionStoreWrapper() {
        properties.getIdempotency().setFailOpen(true);
        RedissonClient redis = mock(RedissonClient.class);
        RBucket<String> bucket = mock(RBucket.class);
        doReturn(bucket).when(redis).getBucket(
                RedissonYcIdempotencyStore.redisKey(SAME_ORDER_STORAGE_KEY), StringCodec.INSTANCE);
        var guarded = new CrossModeYcIdempotencyStore(new RedissonYcIdempotencyStore(redis),
                mock(YcExecutionJobMapper.class), mock(PlatformTransactionManager.class));
        var guardedService = new YcBizExecuteServiceImpl(
                ycExecuteService, guarded, callbackDispatcher, properties, asyncJobService);
        guardedService.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
        var request = baseRequest();
        request.setIdempotencyKey("same-order");

        for (String raw : java.util.List.of("", " ", "null", "{\"status\":\"ACCEPTED\"} {}")) {
            when(bucket.get()).thenReturn(raw);

            var failure = assertThrows(EnginePlatformException.class,
                    () -> guardedService.runWebhook(request, context("consumer-a")));

            assertEquals(EngineErrorCode.REGISTRY_UNAVAILABLE, failure.code());
        }
        verifyNoInteractions(ycExecuteService, callbackDispatcher, asyncJobService);
    }

    private static YcWebhookExecuteRequest baseRequest() {
        YcWebhookExecuteRequest request = new YcWebhookExecuteRequest();
        request.setChainName(CHAIN);
        request.setParams(Map.of("orderId", "O1"));
        request.setAsync(false);
        return request;
    }

    private static WebhookRequestContext context(String consumerCode) {
        return new WebhookRequestContext(
                consumerCode,
                InteractionCryptoSuite.RSA_AES,
                "server-fingerprint",
                Instant.parse("2026-08-05T00:00:00Z"), 1L);
    }

    private static YcDebugResultVO successRaw(String traceId) {
        YcDebugResultVO result = new YcDebugResultVO();
        result.setTraceId(traceId);
        result.setSuccess(true);
        result.setDurationMs(10L);
        result.setMessage("执行成功");
        result.setData(Map.of("ok", true));
        result.setChainVersion("5");
        result.setCompiledHash("hash-5");
        result.setTraceStatus("COMPLETE");
        return result;
    }

    private static YcDebugResultVO failRaw(String traceId, String message) {
        YcDebugResultVO result = new YcDebugResultVO();
        result.setTraceId(traceId);
        result.setSuccess(false);
        result.setDurationMs(5L);
        result.setMessage(message);
        return result;
    }
}
