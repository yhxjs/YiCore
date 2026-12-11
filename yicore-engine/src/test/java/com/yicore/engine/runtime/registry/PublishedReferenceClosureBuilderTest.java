/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.ir.IrDocument;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PublishedReferenceClosureBuilderTest {

    @Test
    void usesExactPublishedChainHashWhenTheMasterContainsANewerDraftHash() {
        YcChain root = chain(1L, "root", 1, 4, "draft-hash", 9L);
        root.setPublishStatus("DIRTY");
        PublishedChainArtifact rootArtifact = artifact("root", "4", "published-hash",
                "groovy", "calc", "3", null, null);

        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadChain("root", "4")).thenReturn(rootArtifact);
        when(artifacts.loadScript("calc", "3")).thenReturn(script("calc", "3", "groovy"));
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRoots()).thenReturn(List.of(root));
        PublishedReferenceClosure closure = new PublishedReferenceClosureBuilder(
                eligibility, artifacts, mock(com.yicore.engine.component.ComponentArtifactRepository.class)).build();

        assertEquals("published-hash", closure.publishedRoots().get("root").hash());
    }

    @Test
    void ignoresUnreferencedPublishedScripts() {
        YcScript current = new YcScript();
        current.setId(20L);
        current.setScriptCode("audit");
        current.setEnable(1);
        current.setPublishedVersionNo(1);
        current.setSourceHash("draft-hash");
        current.setPublishStatus("DIRTY");
        current.setDelFlag("0");
        PublishedScriptArtifact published = script("audit", "1", "groovy");

        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadScript("audit", "1")).thenReturn(published);
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRoots()).thenReturn(List.of());
        PublishedReferenceClosure closure = new PublishedReferenceClosureBuilder(
                eligibility, artifacts, mock(com.yicore.engine.component.ComponentArtifactRepository.class)).build();

        assertTrue(closure.scripts().isEmpty());
    }

    @Test
    void collectsOnlyThePublishedRootReferenceClosure() {
        YcChain root = chain(1L, "root", 1, 4, "root-hash", 9L);
        YcChain child = chain(2L, "child", 0, 2, "child-hash", 3L);
        YcChain disabled = chain(3L, "disabled", 0, 1, "disabled-hash", 1L);
        YcChain draftOnly = chain(4L, "draft-only", 1, null, null, 0L);
        draftOnly.setPublishStatus("DRAFT_ONLY");

        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        PublishedChainArtifact rootArtifact = artifact("root", "4", "root-hash",
                "groovy", "calc", "3", "child", "2");
        PublishedChainArtifact childArtifact = artifact("child", "2", "child-hash",
                "groovy", "calc", "3", null, null);
        PublishedChainArtifact disabledArtifact = artifact("disabled", "1", "disabled-hash",
                "groovy", "disabled-script", "1", null, null);
        when(artifacts.loadChain("root", "4", "root-hash")).thenReturn(rootArtifact);
        when(artifacts.loadChain("root", "4")).thenReturn(rootArtifact);
        when(artifacts.loadChain("child", "2")).thenReturn(childArtifact);
        when(artifacts.loadChain("disabled", "1")).thenReturn(disabledArtifact);
        when(artifacts.loadScript("calc", "3")).thenReturn(script("calc", "3", "groovy"));
        when(artifacts.loadScript("audit", "1")).thenReturn(script("audit", "1", "groovy"));
        when(artifacts.loadScript("audit", "1", "audit-hash"))
                .thenReturn(script("audit", "1", "groovy"));
        when(artifacts.loadScript("disabled-script", "1")).thenReturn(
                script("disabled-script", "1", "groovy"));

        YcScript currentAudit = new YcScript();
        currentAudit.setId(20L);
        currentAudit.setScriptCode("audit");
        currentAudit.setEnable(1);
        currentAudit.setPublishedVersionNo(1);
        currentAudit.setSourceHash("audit-hash");
        currentAudit.setDelFlag("0");
        YcScript disabledCurrent = new YcScript();
        disabledCurrent.setId(21L);
        disabledCurrent.setScriptCode("disabled-script");
        disabledCurrent.setEnable(0);
        disabledCurrent.setPublishedVersionNo(2);
        disabledCurrent.setSourceHash("disabled-current-hash");
        disabledCurrent.setDelFlag("0");
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRoots()).thenReturn(List.of(root));

        var components = mock(com.yicore.engine.component.ComponentArtifactRepository.class);
        var schema = new com.yicore.runtime.contract.FieldSchema(Map.of("type", "object"));
        when(components.resolve("child", "2")).thenReturn(new com.yicore.runtime.compile.ComponentDefinition(
                new com.yicore.runtime.compile.ComponentInvocation("child", "2", schema, schema), childArtifact.document()));
        PublishedReferenceClosure closure = new PublishedReferenceClosureBuilder(
                eligibility, artifacts, components).build();

        assertEquals(Map.of(new ChainArtifactKey("root", "4"), rootArtifact,
                new ChainArtifactKey("child", "2"), childArtifact), closure.chains());
        assertEquals(Map.of(new ScriptArtifactKey("calc", "3"),
                script("calc", "3", "groovy")), closure.scripts());
        assertEquals(new RegistryIdentity("root", "4", "root-hash", 9L),
                closure.publishedRoots().get("root"));
    }

    @Test
    void ignoresHistoricalVersionsWhoseMasterWasDeleted() {
        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRoots()).thenReturn(List.of());
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        PublishedReferenceClosure closure = new PublishedReferenceClosureBuilder(
                eligibility, artifacts, mock(com.yicore.engine.component.ComponentArtifactRepository.class)).build();

        assertTrue(closure.chains().isEmpty());
        assertTrue(closure.scripts().isEmpty());
        assertTrue(closure.publishedRoots().isEmpty());
        verifyNoInteractions(artifacts);
    }

    @Test
    void reusesLoadedChildChainAcrossMultipleRootsWithoutDuplicateLoading() {
        YcChain root1 = chain(1L, "root1", 1, 1, "hash-1", 1L);
        YcChain root2 = chain(2L, "root2", 1, 1, "hash-2", 1L);
        PublishedChainArtifact childArtifact = artifact("shared-child", "1", "child-hash",
                "groovy", "calc", "1", null, null);
        PublishedChainArtifact root1Artifact = artifact("root1", "1", "hash-1",
                null, null, null, "shared-child", "1");
        PublishedChainArtifact root2Artifact = artifact("root2", "1", "hash-2",
                null, null, null, "shared-child", "1");

        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadChain("root1", "1")).thenReturn(root1Artifact);
        when(artifacts.loadChain("root2", "1")).thenReturn(root2Artifact);
        when(artifacts.loadChain("shared-child", "1")).thenReturn(childArtifact);
        when(artifacts.loadScript("calc", "1")).thenReturn(script("calc", "1", "groovy"));

        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRoots()).thenReturn(List.of(root1, root2));

        var components = mock(com.yicore.engine.component.ComponentArtifactRepository.class);
        var schema = new com.yicore.runtime.contract.FieldSchema(Map.of("type", "object"));
        when(components.resolve("shared-child", "1")).thenReturn(new com.yicore.runtime.compile.ComponentDefinition(
                new com.yicore.runtime.compile.ComponentInvocation("shared-child", "1", schema, schema), childArtifact.document()));
        PublishedReferenceClosure closure = new PublishedReferenceClosureBuilder(
                eligibility, artifacts, components).build();

        assertEquals(3, closure.chains().size());
        org.mockito.Mockito.verify(artifacts, org.mockito.Mockito.times(1))
                .loadChain("shared-child", "1");
    }

    @Test
    void usesBatchPreloadToAvoidNPlusOneQueries() {
        YcChain root1 = chain(1L, "root1", 1, 1, "hash-1", 1L);
        YcChain root2 = chain(2L, "root2", 1, 1, "hash-2", 1L);
        PublishedChainArtifact root1Artifact = artifact("root1", "1", "hash-1",
                "groovy", "calc", "1", null, null);
        PublishedChainArtifact root2Artifact = artifact("root2", "1", "hash-2",
                "groovy", "calc", "1", null, null);
        PublishedScriptArtifact scriptArtifact = script("calc", "1", "groovy");

        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadChains(org.mockito.ArgumentMatchers.any())).thenReturn(Map.of(
                new ChainArtifactKey("root1", "1"), root1Artifact,
                new ChainArtifactKey("root2", "1"), root2Artifact));
        when(artifacts.loadScripts(org.mockito.ArgumentMatchers.any())).thenReturn(Map.of(
                new ScriptArtifactKey("calc", "1"), scriptArtifact));

        PublishedRootEligibility eligibility = mock(PublishedRootEligibility.class);
        when(eligibility.findEligibleRoots()).thenReturn(List.of(root1, root2));

        PublishedReferenceClosure closure = new PublishedReferenceClosureBuilder(
                eligibility, artifacts, mock(com.yicore.engine.component.ComponentArtifactRepository.class)).build();

        assertEquals(2, closure.chains().size());
        assertEquals(1, closure.scripts().size());
        org.mockito.Mockito.verify(artifacts, org.mockito.Mockito.never())
                .loadChain(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(artifacts, org.mockito.Mockito.never())
                .loadScript(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    private static PublishedChainArtifact artifact(String code, String version, String hash,
                                                    String language, String scriptCode,
                                                    String scriptVersion, String childCode,
                                                    String childVersion) {
        String ir = """
                {
                  "schemaVersion":"1.1",
                  "chain":{"code":"%s","name":"%s","version":"%s",
                    "root":{"id":"root","type":"SCRIPT","language":"%s",
                      "scriptRef":{"scriptCode":"%s","version":"%s","functionLibraryVersion":"none"},
                      "extensions":{}},"variables":[]},
                  "limits":{"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,
                    "maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui":{"positions":{"root":{"x":0,"y":0}},"notes":{},"collapsedNodeIds":[],
                    "viewport":{"x":0,"y":0,"zoom":1}}
                }
                """.formatted(code, code, version, language, scriptCode, scriptVersion);
        if (childCode != null) {
            ir = ir.replace("\"type\":\"SCRIPT\"", "\"type\":\"COMPONENT_REF\",\"componentRef\":{\"code\":\""
                    + childCode + "\",\"version\":\"" + childVersion + "\"}");
        }
        return new PublishedChainArtifact(new ChainArtifactKey(code, version), ir, hash,
                com.yicore.runtime.ir.IrCodec.shared().decode(ir));
    }

    private static PublishedScriptArtifact script(String code, String version, String language) {
        return new PublishedScriptArtifact(new ScriptArtifactKey(code, version), language, "return 1", "hash-" + code);
    }

    private static YcChain chain(long id, String code, int enable, Integer published,
                                 String hash, long revision) {
        YcChain chain = new YcChain();
        chain.setId(id);
        chain.setChainName(code);
        chain.setEnable(enable);
        chain.setPublishedVersionNo(published);
        chain.setCompiledHash(hash);
        chain.setRegistryRevision(revision);
        chain.setPublishStatus(published == null ? "DRAFT_ONLY" : "PUBLISHED");
        chain.setDelFlag("0");
        return chain;
    }

}
