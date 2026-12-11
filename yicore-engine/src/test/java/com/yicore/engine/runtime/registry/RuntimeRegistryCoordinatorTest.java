/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.registry.ChainRegistry;
import com.yicore.runtime.registry.InMemoryChainRegistry;
import com.yicore.script.host.source.ResolvedScript;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RuntimeRegistryCoordinatorTest {

    @Test
    void generationBookkeepingConvergesAfterRepeatedReplacementAndDoubleClose() throws Exception {
        InMemoryScriptSourceRegistry scripts = spy(new InMemoryScriptSourceRegistry());
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());
        coordinator.replace(candidate(compiledChain("orders", "1"), "hash", 1L));
        for (int index = 0; index < 2_000; index++) {
            RuntimeRegistryLease lease = coordinator.acquirePublished("orders");
            long generation = lease.generation();
            coordinator.replace(candidate(compiledChain("orders", "1"), "hash", 1L));
            lease.close();
            lease.close();
            verify(scripts, times(1)).releaseGeneration(generation);
        }
        assertNoRetiredBookkeeping(coordinator);
    }

    @Test
    void lastCloseRacingReplacementReleasesEachGenerationOnce() throws Exception {
        InMemoryScriptSourceRegistry scripts = spy(new InMemoryScriptSourceRegistry());
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());
        coordinator.replace(candidate(compiledChain("orders", "1"), "hash", 1L));
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int index = 0; index < 300; index++) {
                RuntimeRegistryLease first = coordinator.acquirePublished("orders");
                RuntimeRegistryLease second = coordinator.acquirePublished("orders");
                long generation = first.generation();
                var close = executor.submit(() -> { first.close(); second.close(); });
                var replace = executor.submit(() -> coordinator.replace(
                        candidate(compiledChain("orders", "1"), "hash", 1L)));
                close.get(5, TimeUnit.SECONDS);
                replace.get(5, TimeUnit.SECONDS);
                verify(scripts, times(1)).releaseGeneration(generation);
            }
        }
        assertNoRetiredBookkeeping(coordinator);
    }

    private static void assertNoRetiredBookkeeping(RuntimeRegistryCoordinator coordinator) throws Exception {
        for (var field : RuntimeRegistryCoordinator.class.getDeclaredFields()) {
            field.setAccessible(true);
            Object state = field.get(coordinator);
            if (state instanceof Map<?, ?> map) {
                assertTrue(map.isEmpty(), field.getName() + " retains completed generations");
            } else if (state instanceof Collection<?> collection) {
                assertTrue(collection.isEmpty(), field.getName() + " retains completed generations");
            }
        }
    }

    @Test
    void installsOneCompleteGenerationAndLeasesThePublishedChain() {
        InMemoryScriptSourceRegistry scripts = new InMemoryScriptSourceRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());
        CompiledChain chain = compiledChain("orders", "5");
        ScriptArtifactKey scriptKey = new ScriptArtifactKey("calc", "3");
        RuntimeRegistryCoordinator.Candidate candidate = new RuntimeRegistryCoordinator.Candidate(
                Map.of("orders", chain),
                Map.of(scriptKey, new ResolvedScript("calc", "3", "groovy", "return 3")),
                Map.of("orders", new RegistryIdentity("orders", "5", "hash-5", 9L)));

        coordinator.replace(candidate);

        assertTrue(coordinator.readiness());
        assertEquals(1L, coordinator.snapshot().generation());
        try (RuntimeRegistryLease lease = coordinator.acquirePublished("orders")) {
            assertEquals(1L, lease.generation());
            assertEquals(chain, lease.chain());
            assertEquals("hash-5", lease.identity().hash());
            assertEquals(java.util.Optional.of(new ResolvedScript("calc", "3", "groovy", "return 3")),
                    scripts.find("calc", "3"));
        }
    }

    @Test
    void leasesAnEnvironmentVersionWithoutReplacingTheGlobalPublishedVersion() {
        var chains = new InMemoryChainRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(
                new InMemoryScriptSourceRegistry(), chains);
        CompiledChain current = new CompiledChain("orders", "orders", "2", null, List.of(),
                ExecutionLimits.defaults(), "hash-2");
        CompiledChain deployed = new CompiledChain("orders", "orders", "1", null, List.of(),
                ExecutionLimits.defaults(), "hash-1");
        RegistryIdentity productionIdentity = new RegistryIdentity("orders", "2", "hash-2", 3L);
        RegistryIdentity developmentIdentity = new RegistryIdentity("orders", "1", "hash-1", 0L);
        coordinator.replace(new RuntimeRegistryCoordinator.Candidate(
                Map.of("orders", current), Map.of("orders@1", deployed, "orders@2", current), Map.of(),
                Map.of("orders", productionIdentity),
                Map.of("orders@1", developmentIdentity, "orders@2", productionIdentity),
                Map.of(
                        PublishedReferenceClosure.environmentKey("production", "orders"), productionIdentity,
                        PublishedReferenceClosure.environmentKey("development", "orders"), developmentIdentity)));

        try (RuntimeRegistryLease production = coordinator.acquirePublished("orders");
             RuntimeRegistryLease deployedProduction = coordinator.acquireDeployed("production", "orders");
             RuntimeRegistryLease development = coordinator.acquireDeployed("development", "orders")) {
            assertEquals("2", production.chain().version());
            assertEquals("2", deployedProduction.chain().version());
            assertEquals("1", development.chain().version());
            assertEquals("2", chains.getPublished("orders").version());
        }
    }

    @Test
    void failedReplacementKeepsTheOldHealthySnapshotReady() {
        InMemoryScriptSourceRegistry scripts = new InMemoryScriptSourceRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, new InMemoryChainRegistry());
        CompiledChain oldChain = compiledChain("orders", "5");
        coordinator.replace(candidate(oldChain, "hash-5", 1L));

        assertThrows(IllegalArgumentException.class, () -> coordinator.replace(
                new RuntimeRegistryCoordinator.Candidate(
                        Map.of("different", compiledChain("orders", "6")),
                        Map.of(),
                        Map.of("different", new RegistryIdentity("different", "6", "hash-6", 2L)))));

        assertTrue(coordinator.readiness());
        assertEquals(oldChain, coordinator.snapshot().publishedChains().get("orders"));
        try (RuntimeRegistryLease lease = coordinator.acquirePublished("orders")) {
            assertEquals(oldChain, lease.chain());
        }
    }

    @Test
    void chainReplacementFailureRollsBackScriptsAndAllowsTheSameGenerationToRetry() {
        InMemoryScriptSourceRegistry scripts = new InMemoryScriptSourceRegistry();
        FailOnceChainRegistry chains = new FailOnceChainRegistry();
        RuntimeRegistryCoordinator coordinator = new RuntimeRegistryCoordinator(scripts, chains);
        CompiledChain oldChain = compiledChain("orders", "5");
        ScriptArtifactKey oldScriptKey = new ScriptArtifactKey("calc", "1");
        ResolvedScript oldScript = new ResolvedScript("calc", "1", "groovy", "return 1");
        RuntimeRegistryCoordinator.Candidate oldCandidate = new RuntimeRegistryCoordinator.Candidate(
                Map.of("orders", oldChain), Map.of(oldScriptKey, oldScript),
                Map.of("orders", new RegistryIdentity("orders", "5", "hash-5", 1L)));
        coordinator.replace(oldCandidate);

        CompiledChain nextChain = compiledChain("orders", "6");
        ScriptArtifactKey nextScriptKey = new ScriptArtifactKey("audit", "1");
        ResolvedScript nextScript = new ResolvedScript("audit", "1", "groovy", "return 2");
        RuntimeRegistryCoordinator.Candidate nextCandidate = new RuntimeRegistryCoordinator.Candidate(
                Map.of("orders", nextChain), Map.of(nextScriptKey, nextScript),
                Map.of("orders", new RegistryIdentity("orders", "6", "hash-6", 2L)));
        chains.failNextReplacement();

        assertThrows(IllegalStateException.class, () -> coordinator.replace(nextCandidate));

        assertTrue(coordinator.readiness());
        assertEquals(1L, coordinator.snapshot().generation());
        assertEquals(oldChain, coordinator.snapshot().publishedChains().get("orders"));
        assertEquals(oldChain, chains.getPublished("orders"));
        assertEquals(1L, scripts.currentGeneration());
        assertEquals(Map.of(oldScriptKey, oldScript), scripts.snapshot());
        assertTrue(scripts.snapshot(2).isEmpty());

        coordinator.replace(nextCandidate);

        assertTrue(coordinator.readiness());
        assertEquals(2L, coordinator.snapshot().generation());
        assertEquals(nextChain, coordinator.snapshot().publishedChains().get("orders"));
        assertEquals(nextChain, chains.getPublished("orders"));
        assertEquals(2L, scripts.currentGeneration());
        assertEquals(Map.of(nextScriptKey, nextScript), scripts.snapshot());
    }

    private static RuntimeRegistryCoordinator.Candidate candidate(
            CompiledChain chain, String hash, long revision) {
        return new RuntimeRegistryCoordinator.Candidate(
                Map.of(chain.code(), chain), Map.of(),
                Map.of(chain.code(), new RegistryIdentity(chain.code(), chain.version(), hash, revision)));
    }

    private static CompiledChain compiledChain(String code, String version) {
        return new CompiledChain(code, code, version, null, List.of(),
                ExecutionLimits.defaults(), "");
    }

    private static final class FailOnceChainRegistry implements ChainRegistry {
        private final InMemoryChainRegistry delegate = new InMemoryChainRegistry();
        private boolean failNextReplacement;

        private void failNextReplacement() {
            failNextReplacement = true;
        }

        @Override
        public CompiledChain get(String chainCode, String version) {
            return delegate.get(chainCode, version);
        }

        @Override
        public CompiledChain getPublished(String chainCode) {
            return delegate.getPublished(chainCode);
        }

        @Override
        public void publish(CompiledChain chain) {
            delegate.publish(chain);
        }

        @Override
        public void unload(String chainCode) {
            delegate.unload(chainCode);
        }

        @Override
        public void replaceAllPublished(Collection<CompiledChain> published) {
            if (failNextReplacement) {
                failNextReplacement = false;
                throw new IllegalStateException("simulated chain registry replacement failure");
            }
            delegate.replaceAllPublished(published);
        }
    }
}
