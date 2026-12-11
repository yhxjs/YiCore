/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.web.R;
import com.yicore.engine.domain.po.YcExecutionJob;
import com.yicore.engine.domain.vo.YcExecutionJobVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.execute.job.ExecutionJobOperationService;
import com.yicore.engine.execute.job.ExecutionJobStatus;
import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class YcExecutionJobControllerTest {
    @org.junit.jupiter.api.BeforeEach void tenantIdentity() {
        var actor = new com.yicore.common.security.LoginUser(); actor.setUserId(1L); actor.setTenantId(1L); actor.setSuperAdmin(true);
        com.yicore.common.security.SecurityContext.set(actor);
    }
    @org.junit.jupiter.api.AfterEach void clearTenantIdentity() { com.yicore.common.security.SecurityContext.clear(); }


    private static final Instant NOW = Instant.parse("2026-08-05T03:00:00Z");

    @Mock
    private YcExecutionJobMapper mapper;

    private ExecutionProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private ExecutionJobOperationService operations;
    private YcExecutionJobController controller;

    @BeforeEach
    void setUp() {
        properties = new ExecutionProperties();
        meterRegistry = new SimpleMeterRegistry();
        operations = new ExecutionJobOperationService(
                mapper, properties, Clock.fixed(NOW, ZoneOffset.UTC), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        operations.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        controller = new YcExecutionJobController(operations);
        lenient().when(mapper.lockAdmission()).thenReturn(1);
    }

    @Test
    void executionJobRoutesBindIdsBeforeCallingOperations() throws Exception {
        var operations = mock(ExecutionJobOperationService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new YcExecutionJobController(operations)).build();
        mvc.perform(get("/api/execution-jobs/42")).andExpect(status().isOk());
        mvc.perform(post("/api/execution-jobs/43/cancel")).andExpect(status().isOk());
        mvc.perform(post("/api/execution-jobs/44/requeue")).andExpect(status().isOk());
        verify(operations).query(42L);
        verify(operations).cancel(43L);
        verify(operations).requeueDeadLetter(44L);
        mvc.perform(get("/api/execution-jobs/not-a-number")).andExpect(status().isBadRequest());
        verifyNoMoreInteractions(operations);
    }

    @Test
    void endpointLivesOutsideAnonymousWebhookNamespace() {
        RequestMapping mapping = YcExecutionJobController.class
                .getAnnotation(RequestMapping.class);

        assertEquals("/api/execution-jobs", mapping.value()[0]);
        assertFalse(mapping.value()[0].startsWith("/api/webhook/"));
    }

    @Test
    void queryReturnsOperationalStateWithoutPayloadOrLeaseOwner() throws Exception {
        when(mapper.selectByExecId(42L)).thenReturn(failedDeadLetter());

        R<YcExecutionJobVO> response = controller.query(42L);

        assertEquals(R.SUCCESS, response.getCode());
        assertEquals("FAILED", response.getData().status());
        assertTrue(response.getData().deadLetter());
        String json = new ObjectMapper().findAndRegisterModules()
                .writeValueAsString(response.getData());
        assertFalse(json.contains("payloadCiphertext"));
        assertFalse(json.contains("resultCiphertext"));
        assertFalse(json.contains("leaseOwner"));
    }

    @Test
    void queryExposesIndeterminateStateWithoutCallingItDeadLetter() {
        YcExecutionJob indeterminate = job(ExecutionJobStatus.INDETERMINATE);
        indeterminate.setFailureStage("EXECUTION");
        indeterminate.setLastErrorCode("EXECUTION_OUTCOME_INDETERMINATE");
        when(mapper.selectByExecId(42L)).thenReturn(indeterminate);

        YcExecutionJobVO result = operations.query(42L);

        assertEquals("INDETERMINATE", result.status());
        assertFalse(result.deadLetter());
        assertEquals("EXECUTION_OUTCOME_INDETERMINATE", result.lastErrorCode());
    }

    @Test
    void cancelTransitionsOnlyQueuedJob() {
        YcExecutionJob queued = job(ExecutionJobStatus.QUEUED);
        when(mapper.selectByExecId(42L)).thenReturn(queued);
        when(mapper.cancelQueued(42L, NOW)).thenReturn(1);

        YcExecutionJobVO result = operations.cancel(42L);

        assertEquals("CANCELLED", result.status());
        verify(mapper).cancelQueued(42L, NOW);
        assertEquals(1, jobMetric("cancelled"));
    }

    @Test
    void cancelRejectsRunningJob() {
        when(mapper.selectByExecId(42L)).thenReturn(job(ExecutionJobStatus.RUNNING));

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> operations.cancel(42L));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
    }

    @Test
    void requeueCannotBypassAdmissionCapacity() {
        when(mapper.selectByExecId(42L)).thenReturn(failedDeadLetter());
        when(mapper.countPendingForAdmission()).thenReturn(10000L);

        EnginePlatformException failure = assertThrows(EnginePlatformException.class,
                () -> operations.requeueDeadLetter(42L));

        assertEquals(EngineErrorCode.EXECUTION_CAPACITY_EXCEEDED, failure.code());
        verify(mapper, never()).requeueDeadLetter(anyLong(), anyInt(), any());
    }

    @Test
    void requeueResetsOnlyDeadLetter() {
        YcExecutionJob failed = failedDeadLetter();
        when(mapper.selectByExecId(42L)).thenReturn(failed);
        when(mapper.requeueDeadLetter(42L, 3, NOW)).thenReturn(1);

        YcExecutionJobVO result = operations.requeueDeadLetter(42L);

        assertEquals("QUEUED", result.status());
        assertEquals(0, result.attemptCount());
        assertFalse(result.deadLetter());
        verify(mapper).requeueDeadLetter(42L, 3, NOW);
        assertEquals(1, jobMetric("retried"));
    }

    @Test
    void requeueRejectsBusinessFailureThatIsNotDeadLettered() {
        YcExecutionJob failed = job(ExecutionJobStatus.FAILED);
        when(mapper.selectByExecId(42L)).thenReturn(failed);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> operations.requeueDeadLetter(42L));

        assertEquals(EngineErrorCode.CONCURRENT_MODIFICATION, failure.code());
    }

    @Test
    void missingJobReturnsResourceNotFound() {
        when(mapper.selectByExecId(404L)).thenReturn(null);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> operations.query(404L));

        assertEquals(EngineErrorCode.RESOURCE_NOT_FOUND, failure.code());
    }

    private static YcExecutionJob failedDeadLetter() {
        YcExecutionJob job = job(ExecutionJobStatus.FAILED);
        job.setAttemptCount(3);
        job.setFailureStage("CALLBACK");
        job.setLastErrorCode("CALLBACK_RETRY_EXHAUSTED");
        job.setLastErrorMessage("callback failed");
        job.setDeadLetteredAt(NOW.minusSeconds(30));
        job.setCompletedAt(NOW.minusSeconds(30));
        job.setPayloadCiphertext("v1.secret-request");
        job.setResultCiphertext("v1.secret-result");
        job.setLeaseOwner("private-worker-id");
        return job;
    }

    private static YcExecutionJob job(ExecutionJobStatus status) {
        YcExecutionJob job = new YcExecutionJob(); job.setTenantId(1L);
        job.setExecId(42L);
        job.setTraceId("trace-42");
        job.setChainName("orders");
        job.setStatus(status.name());
        job.setAttemptCount(1);
        job.setMaxAttempts(3);
        job.setNextAttemptAt(NOW);
        job.setLeaseUntil(NOW.plusSeconds(60));
        job.setStartedAt(NOW.minusSeconds(60));
        job.setCreateTime(NOW.minusSeconds(90));
        job.setUpdateTime(NOW.minusSeconds(30));
        return job;
    }

    private double jobMetric(String outcome) {
        return meterRegistry.get("yicore.execution.jobs")
                .tag("outcome", outcome).counter().count();
    }
}
