/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.integration;

import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.domain.vo.YcTraceDetailVO;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import com.yicore.engine.runtime.registry.InMemoryScriptSourceRegistry;
import com.yicore.engine.runtime.registry.ScriptArtifactKey;
import com.yicore.engine.service.impl.YcTraceServiceImpl;
import com.yicore.engine.support.ClasspathWorkerLauncher;
import com.yicore.engine.trace.TraceWorkspaceProperties;
import com.yicore.engine.trace.UnknownTraceReconciler;
import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.script.host.ScriptHostExecutor;
import com.yicore.script.host.ScriptHostFactory;
import com.yicore.script.host.source.ResolvedScript;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimePlatformWiringTest {
    @org.junit.jupiter.api.BeforeEach void tenantIdentity() {
        var actor = new com.yicore.common.security.LoginUser(); actor.setUserId(1L); actor.setTenantId(1L); actor.setSuperAdmin(true);
        com.yicore.common.security.SecurityContext.set(actor);
    }
    @org.junit.jupiter.api.AfterEach void clearTenantIdentity() { com.yicore.common.security.SecurityContext.clear(); }


    @TempDir
    Path tempRoot;

    @Test
    void traceDetailReturnsPinnedIdentityAndAllFourteenRuntimeEvents() {
        YcExecLog record = new YcExecLog(); record.setTenantId(1L);
        record.setId(41L);
        record.setTraceId("trace-41");
        record.setChainName("orders");
        record.setChainVersion("7");
        record.setCompiledHash("sha256:compiled");
        record.setTraceStatus("COMPLETE");
        record.setLastEventSequence(14L);
        record.setSuccess(1);

        List<YcExecStep> events = Arrays.stream(TraceEventType.values())
                .map(type -> event(type.ordinal() + 1, type))
                .toList();
        YcExecLogMapper logs = mock(YcExecLogMapper.class);
        when(logs.selectOne(any())).thenReturn(record);
        YcExecStepMapper steps = mock(YcExecStepMapper.class);
        when(steps.selectList(any())).thenReturn(events);
        YcTraceServiceImpl service = new YcTraceServiceImpl(
                logs, steps, mock(UnknownTraceReconciler.class),
                new TraceWorkspaceProperties(), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());

        YcTraceDetailVO detail = service.getByTraceId("trace-41");

        assertEquals("trace-41", detail.getTraceId());
        assertEquals("orders", detail.getChainCode());
        assertEquals("7", detail.getChainVersion());
        assertEquals("sha256:compiled", detail.getCompiledHash());
        assertEquals("COMPLETE", detail.getTraceStatus());
        assertEquals(14L, detail.getLastEventSequence());
        assertEquals(
                Arrays.stream(TraceEventType.values()).map(Enum::name).toList(),
                detail.getSteps().stream().map(step -> step.getEventType()).toList());
        assertTrue(detail.getSteps().stream().allMatch(step -> "orders".equals(step.getChainCode())));
        assertTrue(detail.getSteps().stream().allMatch(step -> "7".equals(step.getChainVersion())));
    }

    @Test
    void realWorkersValidateUnpublishedDraftsThenExecutePublishedGroovyAndJavaScript() {
        InMemoryScriptSourceRegistry sources = new InMemoryScriptSourceRegistry();
        RuntimePlatformProperties properties = new RuntimePlatformProperties();
        properties.setWorkerMode("CONTAINER");

        try (ScriptHostExecutor host = new ScriptHostFactory().create(
                properties.toScriptHostConfig(), sources,
                Optional.of(new ClasspathWorkerLauncher(tempRoot)))) {
            var groovyValidation = host.validate(new ScriptValidationRequest(
                    "validate-groovy-draft", "groovy", "groovy-draft", "1",
                    "1.intdiv(0)"));
            var jsValidation = host.validate(new ScriptValidationRequest(
                    "validate-js-draft", "js", "js-draft", "1",
                    "throw new Error('validation must not execute the body');"));

            assertTrue(groovyValidation.success());
            assertTrue(jsValidation.success());
            assertFalse(sources.find("groovy-draft", "1").isPresent());
            assertFalse(sources.find("js-draft", "1").isPresent());

            sources.installGeneration(1, Map.of(
                    new ScriptArtifactKey("groovy-published", "1"),
                    new ResolvedScript("groovy-published", "1", "groovy",
                            "return [actual: input.value + 1]"),
                    new ScriptArtifactKey("js-published", "1"),
                    new ResolvedScript("js-published", "1", "js",
                            "return { actual: input.value + 2 };")));

            var groovy = host.execute(execution("groovy-published", "groovy", 5));
            var javascript = host.execute(execution("js-published", "js", 5));

            assertTrue(groovy.success(), () -> String.valueOf(groovy.error()));
            assertTrue(javascript.success(), () -> String.valueOf(javascript.error()));
            assertEquals(Map.of("actual", 6), groovy.output());
            assertEquals(Map.of("actual", 7), javascript.output());
            assertNull(groovy.error());
            assertNull(javascript.error());
        }
    }

    private static YcExecStep event(int sequence, TraceEventType type) {
        YcExecStep event = new YcExecStep();
        event.setId((long) sequence);
        event.setExecId(41L);
        event.setTraceId("trace-41");
        event.setStepOrder(sequence);
        event.setNodeId(type == TraceEventType.CHAIN_STARTED
                || type == TraceEventType.CHAIN_FINISHED ? null : "node-" + sequence);
        event.setNodeName(event.getNodeId());
        event.setNodeType("SCRIPT");
        event.setEventType(type.name());
        event.setAttempt(type == TraceEventType.ATTEMPT_STARTED
                || type == TraceEventType.ATTEMPT_FINISHED ? 2 : 0);
        event.setChainCode("orders");
        event.setChainVersion("7");
        event.setDetailJson("{\"fixture\":true}");
        event.setStartTime(new Date(sequence * 1_000L));
        event.setEndTime(new Date(sequence * 1_000L));
        event.setDurationMs(1L);
        return event;
    }

    private static ScriptExecutionRequest execution(
            String scriptCode, String language, int value) {
        return new ScriptExecutionRequest(
                "request-" + scriptCode,
                "trace-" + scriptCode,
                "node-" + scriptCode,
                language,
                scriptCode,
                "1",
                Map.of("value", value),
                5_000,
                1_048_576);
    }

}
