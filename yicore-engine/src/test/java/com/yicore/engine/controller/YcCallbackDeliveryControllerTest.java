/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.web.R;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.domain.vo.YcCallbackDeliveryVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryEventType;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryOperationService;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliverySource;
import com.yicore.engine.interaction.callback.delivery.CallbackDeliveryStatus;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class YcCallbackDeliveryControllerTest {

    private static final Instant NOW = Instant.parse("2026-08-05T05:00:00Z");

    @Mock
    private YcCallbackDeliveryMapper mapper;

    private ExecutionProperties properties;
    private CallbackDeliveryOperationService operations;
    private YcCallbackDeliveryController controller;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        properties = new ExecutionProperties();
        properties.getCallback().setMaxAttempts(4);
        operations = new CallbackDeliveryOperationService(
                mapper, properties, Clock.fixed(NOW, ZoneOffset.UTC), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        meterRegistry = new SimpleMeterRegistry();
        operations.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        controller = new YcCallbackDeliveryController(operations);
    }

    @Test
    void callbackRoutesBindExecutionAndDeliveryIdsSeparately() throws Exception {
        var operations = mock(CallbackDeliveryOperationService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new YcCallbackDeliveryController(operations)).build();
        mvc.perform(get("/api/callback-deliveries/by-execution/42")).andExpect(status().isOk());
        mvc.perform(post("/api/callback-deliveries/100/redrive")).andExpect(status().isOk());
        verify(operations).queryByExecution(42L);
        verify(operations).redrive(100L);
        mvc.perform(post("/api/callback-deliveries/not-a-number/redrive")).andExpect(status().isBadRequest());
        verifyNoMoreInteractions(operations);
    }

    @Test
    void endpointLivesOutsideAnonymousWebhookNamespace() {
        RequestMapping mapping = YcCallbackDeliveryController.class
                .getAnnotation(RequestMapping.class);

        assertEquals("/api/callback-deliveries", mapping.value()[0]);
        assertFalse(mapping.value()[0].startsWith("/api/webhook/"));
    }

    @Test
    void queryReturnsOperationalStateWithoutSensitiveDeliveryMaterial() throws Exception {
        when(mapper.selectByExecution(
                42L, CallbackDeliveryEventType.CHAIN_FINISHED.name()))
                .thenReturn(deadLetter());

        R<YcCallbackDeliveryVO> response = controller.queryByExecution(42L);

        assertEquals(R.SUCCESS, response.getCode());
        assertEquals("DEAD_LETTER", response.getData().status());
        assertTrue(response.getData().deadLetter());
        assertEquals(3, response.getData().attemptCount());
        String json = new ObjectMapper().findAndRegisterModules()
                .writeValueAsString(response.getData());
        assertFalse(json.contains("payloadCiphertext"));
        assertFalse(json.contains("callbackPath"));
        assertFalse(json.contains("leaseOwner"));
        assertFalse(json.contains("consumerCode"));
        assertFalse(json.contains("deliveryKey"));
        assertFalse(json.contains("v1.secret-payload"));
        assertFalse(json.contains("private-worker-id"));
    }

    @Test
    void redriveResetsOnlyDeadLetterUsingCurrentRetryCeiling() {
        YcCallbackDelivery dead = deadLetter();
        when(mapper.selectByDeliveryId(100L)).thenReturn(dead);
        when(mapper.redriveDeadLetter(100L, 4, NOW)).thenReturn(1);

        YcCallbackDeliveryVO redriven = controller.redrive(100L).getData();

        assertEquals(CallbackDeliveryStatus.PENDING.name(), redriven.status());
        assertEquals(0, redriven.attemptCount());
        assertEquals(4, redriven.maxAttempts());
        assertFalse(redriven.deadLetter());
        assertEquals(NOW, redriven.nextAttemptAt());
        verify(mapper).redriveDeadLetter(100L, 4, NOW);
        assertEquals(1, callbackMetric("sync", "redriven"));
    }

    @ParameterizedTest
    @EnumSource(value = CallbackDeliveryStatus.class, names = "DEAD_LETTER", mode = EnumSource.Mode.EXCLUDE)
    void redriveRejectsEveryNonDeadLetterState(CallbackDeliveryStatus status) {
        YcCallbackDelivery delivery = delivery(status);
        when(mapper.selectByDeliveryId(100L)).thenReturn(delivery);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> operations.redrive(100L));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
        verify(mapper, never()).redriveDeadLetter(100L, 4, NOW);
    }

    @Test
    void concurrentStateChangeReturnsConflict() {
        when(mapper.selectByDeliveryId(100L)).thenReturn(deadLetter());
        when(mapper.redriveDeadLetter(100L, 4, NOW)).thenReturn(0);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> operations.redrive(100L));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
    }

    @Test
    void missingDeliveryReturnsResourceNotFound() {
        when(mapper.selectByExecution(
                404L, CallbackDeliveryEventType.CHAIN_FINISHED.name()))
                .thenReturn(null);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> operations.queryByExecution(404L));

        assertEquals(EngineErrorCode.RESOURCE_NOT_FOUND, failure.code());
    }

    private static YcCallbackDelivery deadLetter() {
        YcCallbackDelivery delivery = delivery(CallbackDeliveryStatus.DEAD_LETTER);
        delivery.setAttemptCount(3);
        delivery.setLastHttpStatus(503);
        delivery.setLastErrorCode("HTTP_RETRYABLE");
        delivery.setLastErrorMessage("callback returned HTTP 503");
        delivery.setDeadLetteredAt(NOW.minusSeconds(30));
        delivery.setCompletedAt(NOW.minusSeconds(30));
        delivery.setPayloadCiphertext("v1.secret-payload");
        delivery.setCallbackPath("/private/callback");
        delivery.setConsumerCode("private-consumer");
        delivery.setDeliveryKey("private-delivery-key");
        delivery.setLeaseOwner("private-worker-id");
        return delivery;
    }

    private static YcCallbackDelivery delivery(CallbackDeliveryStatus status) {
        YcCallbackDelivery delivery = new YcCallbackDelivery();
        delivery.setDeliveryId(100L);
        delivery.setExecId(42L);
        delivery.setTraceId("trace-42");
        delivery.setSource(CallbackDeliverySource.SYNC.name());
        delivery.setEventType(CallbackDeliveryEventType.CHAIN_FINISHED.name());
        delivery.setStatus(status.name());
        delivery.setAttemptCount(1);
        delivery.setMaxAttempts(3);
        delivery.setNextAttemptAt(NOW.plusSeconds(30));
        delivery.setLeaseUntil(NOW.plusSeconds(60));
        delivery.setFirstAttemptAt(NOW.minusSeconds(60));
        delivery.setCreateTime(NOW.minusSeconds(90));
        delivery.setUpdateTime(NOW.minusSeconds(30));
        return delivery;
    }

    private double callbackMetric(String source, String outcome) {
        return meterRegistry.get("yicore.callback.delivery.jobs")
                .tags("source", source, "outcome", outcome)
                .counter().count();
    }
}
