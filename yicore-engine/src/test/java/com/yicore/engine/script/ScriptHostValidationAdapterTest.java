/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import com.yicore.engine.runtime.registry.InMemoryScriptSourceRegistry;
import com.yicore.engine.support.ClasspathWorkerLauncher;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.host.ScriptHostExecutor;
import com.yicore.script.host.ScriptHostFactory;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScriptHostValidationAdapterTest {
    @Test
    void mapsDraftSourceToHostValidationWithoutUsingTheSourceRegistry() {
        ScriptHostExecutor host = mock(ScriptHostExecutor.class);
        AtomicReference<ScriptValidationRequest> request = new AtomicReference<>();
        when(host.validate(any())).thenAnswer(invocation -> {
            request.set(invocation.getArgument(0));
            return new ScriptValidationResult(true, null);
        });

        ScriptValidationOutcome outcome = new ScriptHostValidationAdapter(host, () -> "validate-1")
                .validate("calc", "3", "groovy", "return 3");

        assertTrue(outcome.success());
        assertEquals(new ScriptValidationRequest("validate-1", "groovy", "calc", "3", "return 3"),
                request.get());
    }

    @TempDir
    Path tempRoot;

    @Test
    void validatesUnpublishedDraftInRealWorkerWithoutExecutingItsBody() {
        InMemoryScriptSourceRegistry sources = new InMemoryScriptSourceRegistry();
        RuntimePlatformProperties properties = new RuntimePlatformProperties();
        properties.setWorkerMode("CONTAINER");

        try (ScriptHostExecutor host = new ScriptHostFactory().create(
                properties.toScriptHostConfig(), sources,
                Optional.of(new ClasspathWorkerLauncher(tempRoot)))) {
            YcScriptMapper scripts = mock(YcScriptMapper.class);
            YcScriptVersionMapper versions = mock(YcScriptVersionMapper.class);
            when(scripts.selectOne(any())).thenReturn(null);
            when(versions.insert(any(YcScriptVersion.class))).thenReturn(1);
            when(scripts.insert(any(YcScript.class))).thenReturn(1);

            ScriptVersionServiceImpl service = new ScriptVersionServiceImpl(
                    scripts, versions, new ScriptHostValidationAdapter(host, () -> "validate-draft"),
                    new com.fasterxml.jackson.databind.ObjectMapper(), mock(RegistryClusterSyncPublisherPort.class));
            YcScriptVersion draft = service.create(
                    "throwing-draft", "Throwing draft", "groovy", "1.intdiv(0)", "alice");
            ArgumentCaptor<YcScript> scriptCaptor = ArgumentCaptor.forClass(YcScript.class);
            org.mockito.Mockito.verify(scripts).insert(scriptCaptor.capture());
            YcScript script = scriptCaptor.getValue();

            assertFalse(sources.find("throwing-draft", "1").isPresent());
            when(scripts.selectById(script.getId())).thenReturn(script);
            when(scripts.selectByIdForUpdate(script.getId())).thenReturn(script);
            when(versions.selectExact(script.getId(), 1)).thenReturn(draft);
            when(versions.updateValidationReceipt(
                    anyLong(), anyInt(), anyString(), anyString(), anyString())).thenReturn(1);
            when(scripts.updateValidationStatus(
                    anyLong(), anyInt(), anyString(), anyString(), anyString())).thenReturn(1);

            ScriptValidationReceipt receipt = service.validate(
                    script.getId(), 1, draft.getSourceHash(), "alice");

            assertTrue(receipt.success());
            assertFalse(sources.find("throwing-draft", "1").isPresent());
        }
    }
}
