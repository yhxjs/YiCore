/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.mapper.*;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.ir.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReleaseAdmissionQueriesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final YcScriptMapper scripts = mock(YcScriptMapper.class);
    private final YcScriptVersionMapper versions = mock(YcScriptVersionMapper.class);
    private final ScriptWorkerIdentity worker = mock(ScriptWorkerIdentity.class);
    private boolean tenantEnabled = true;
    private String manifest;
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class, call -> {
        String sql = call.getArgument(0);
        if (sql.startsWith("SELECT d.tenant_id")) return List.of(1L);
        if (sql.startsWith("SELECT COUNT(*) FROM yc_tenant")) return tenantEnabled ? 1L : 0L;
        if (sql.startsWith("SELECT COUNT(*) FROM yc_script")) return 1L;
        if (sql.contains("yc_flow_version")) return List.of(manifest);
        throw new AssertionError("Unexpected query: " + sql);
    });
    private final ReleaseDependencies releases = new ReleaseDependencies(
            new PublishedArtifactLoader(mock(YcChainMapper.class), mock(YcChainVersionMapper.class), scripts, versions), jdbc, worker);

    @ParameterizedTest
    @ValueSource(ints = {1, 10, 100})
    void admissionReadsEachUniqueScriptOncePerRequest(int nodeCount) throws Exception {
        var chain = chain(nodeCount, 1);

        releases.requireExecutable(chain);

        assertEquals(4, mockingDetails(jdbc).getInvocations().size());
        verify(scripts, times(1)).selectRuntimeIdentity("shared");
        verify(versions, times(1)).selectRuntimeArtifact(7L, 1);
        // A second admission must observe current authorization and version rows.
        releases.requireExecutable(chain);
        verify(scripts, times(2)).selectRuntimeIdentity("shared");
        verify(versions, times(2)).selectRuntimeArtifact(7L, 1);
        tenantEnabled = false;
        assertEquals(403, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
    }

    @Test
    void distinctVersionsAreVerifiedAndMissingVersionsAreRejectedOnTheNextRequest() throws Exception {
        var chain = chain(20, 2);

        releases.requireExecutable(chain);

        verify(versions).selectRuntimeArtifact(7L, 1);
        verify(versions).selectRuntimeArtifact(7L, 2);
        when(versions.selectRuntimeArtifact(7L, 2)).thenReturn(null);
        assertEquals(400, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
    }

    @Test
    void workerBuildChangeRejectsThePublishedManifestUntilRevalidated() throws Exception {
        var chain = chain(2, 1);
        releases.requireExecutable(chain);
        when(worker.fingerprint()).thenReturn("updated-worker-build");
        assertEquals(409, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
        manifest = json.writeValueAsString(releases.describe(chain));
        assertDoesNotThrow(() -> releases.requireExecutable(chain));
    }

    private CompiledChain chain(int nodeCount, int versionCount) throws Exception {
        when(worker.fingerprint()).thenReturn("worker-build");
        var script = new YcScript();
        script.setId(7L); script.setScriptCode("shared"); script.setLanguage("groovy");
        when(scripts.selectRuntimeIdentity("shared")).thenReturn(script);
        for (int version = 1; version <= versionCount; version++) {
            var row = new YcScriptVersion();
            row.setScriptId(7L); row.setVersionNo(version); row.setLanguage("groovy");
            row.setSource("return " + version);
            row.setSourceHash(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(row.getSource().getBytes(StandardCharsets.UTF_8))));
            when(versions.selectRuntimeArtifact(7L, version)).thenReturn(row);
        }
        var children = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < nodeCount; i++) children.add(Map.of("id", "script_" + i, "type", "SCRIPT",
                "language", "groovy", "scriptRef", Map.of("scriptCode", "shared",
                        "version", Integer.toString(i % versionCount + 1), "functionLibraryVersion", "none")));
        var root = json.convertValue(Map.of("id", "root", "type", "THEN", "children", children), NodeDefinition.class);
        var document = new IrDocument("1.1", new ChainDefinition("flow", "flow", "1", root, List.of()),
                ExecutionLimits.defaults(), UiMetadata.empty());
        var chain = new DefaultRuntimeCompiler(new MutableComponentRegistry(), (code, version) -> null).compile(document);
        manifest = json.writeValueAsString(releases.describe(chain));
        clearInvocations(jdbc, scripts, versions);
        return chain;
    }
}
