/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.registry.InMemoryChainRegistry;
import com.yicore.script.host.source.ResolvedScript;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeRegistryStartupLoaderTest {

    @Test
    void compilesRootsThenPublishesOneCompleteGeneration() {
        PublishedChainArtifact artifact = artifact("orders", "5", "hash-5");
        PublishedScriptArtifact script = new PublishedScriptArtifact(
                new ScriptArtifactKey("calc", "3"), "groovy", "return 3", "script-hash");
        PublishedReferenceClosure closure = new PublishedReferenceClosure(
                Map.of(artifact.key(), artifact), Map.of(script.key(), script),
                Map.of("orders", new RegistryIdentity("orders", "5", "hash-5", 7L)));
        PublishedReferenceClosureBuilder builder = mock(PublishedReferenceClosureBuilder.class);
        when(builder.build()).thenReturn(closure);
        RuntimeCompiler compiler = mock(RuntimeCompiler.class);
        when(compiler.compile(artifact.document())).thenReturn(
                new CompiledChain("orders", "orders", "5", null, java.util.List.of(),
                        ExecutionLimits.defaults(), "hash-5"));
        InMemoryScriptSourceRegistry scripts = new InMemoryScriptSourceRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());

        RuntimeRegistryStartupLoader loader = new RuntimeRegistryStartupLoader(builder, compiler, coordinator);
        loader.loadAuthoritativeState();

        assertTrue(coordinator.readiness());
        assertEquals(1L, coordinator.snapshot().generation());
        assertEquals("5", coordinator.snapshot().publishedChains().get("orders").version());
        assertEquals(java.util.Optional.of(new ResolvedScript("calc", "3", "groovy", "return 3")),
                scripts.find("calc", "3"));
    }

    @Test
    void failedCompilationPreservesOldHealthySnapshotAndReadiness() {
        RuntimeCompiler compiler = mock(RuntimeCompiler.class);
        InMemoryScriptSourceRegistry scripts = new InMemoryScriptSourceRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());
        CompiledChain oldChain = compiledChain("orders", "4");
        coordinator.replace(new RuntimeRegistryCoordinator.Candidate(
                Map.of("orders", oldChain), Map.of(),
                Map.of("orders", new RegistryIdentity("orders", "4", "old-hash", 1L))));

        PublishedChainArtifact bad = artifact("orders", "5", "hash-5");
        PublishedReferenceClosure closure = new PublishedReferenceClosure(
                Map.of(bad.key(), bad), Map.of(),
                Map.of("orders", new RegistryIdentity("orders", "5", "hash-5", 2L)));
        PublishedReferenceClosureBuilder builder = mock(PublishedReferenceClosureBuilder.class);
        when(builder.build()).thenReturn(closure);
        when(compiler.compile(bad.document())).thenReturn(
                new CompiledChain("orders", "orders", "5", null, java.util.List.of(),
                        ExecutionLimits.defaults(), "wrong-hash"));

        RuntimeRegistryStartupLoader loader = new RuntimeRegistryStartupLoader(builder, compiler, coordinator);

        assertThrows(RuntimeException.class, loader::loadAuthoritativeState);
        assertTrue(coordinator.readiness());
        assertEquals(oldChain, coordinator.snapshot().publishedChains().get("orders"));
        assertEquals(1L, coordinator.snapshot().generation());
        try (RuntimeRegistryLease lease = coordinator.acquirePublished("orders")) {
            assertEquals(oldChain, lease.chain());
        }
    }

    private static PublishedChainArtifact artifact(String code, String version, String hash) {
        String ir = StrictIrFixtures.ir(code, version);
        return new PublishedChainArtifact(new ChainArtifactKey(code, version), ir, hash, IrCodec.shared().decode(ir));
    }

    private static CompiledChain compiledChain(String code, String version) {
        return new CompiledChain(code, code, version, null, java.util.List.of(),
                ExecutionLimits.defaults(), "");
    }
}
