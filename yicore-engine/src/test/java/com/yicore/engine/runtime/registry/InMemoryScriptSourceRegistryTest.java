/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.script.host.source.ResolvedScript;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryScriptSourceRegistryTest {

    @Test
    void artifactKeysRequireAStrictPositiveDecimalVersion() {
        for (String version : new String[]{"0", "-1", "01", "abc", "latest"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ScriptArtifactKey("calc", version));
            assertThrows(IllegalArgumentException.class,
                    () -> new ChainArtifactKey("orders", version));
        }
    }

    @Test
    void findTreatsAnInvalidVersionAsMissing() {
        InMemoryScriptSourceRegistry registry = new InMemoryScriptSourceRegistry();
        assertTrue(registry.find("calc", "abc").isEmpty());
        assertTrue(registry.find("calc", "01").isEmpty());
    }

    @Test
    void keepsImmutableExactSourcesAcrossLiveGenerations() {
        InMemoryScriptSourceRegistry registry = new InMemoryScriptSourceRegistry();
        ScriptArtifactKey calcV3 = new ScriptArtifactKey("calc", "3");
        ResolvedScript scriptV3 = new ResolvedScript("calc", "3", "groovy", "return 3");
        registry.installGeneration(1, Map.of(calcV3, scriptV3));

        assertEquals(java.util.Optional.of(scriptV3), registry.find("calc", "3"));
        assertEquals(Map.of(calcV3, scriptV3), registry.snapshot(1));
        assertThrows(UnsupportedOperationException.class,
                () -> registry.snapshot(1).put(calcV3, scriptV3));

        registry.installGeneration(2, Map.of(
                calcV3, scriptV3,
                new ScriptArtifactKey("audit", "1"),
                new ResolvedScript("audit", "1", "js", "42")));
        assertEquals(java.util.Optional.of(scriptV3), registry.find("calc", "3"));
        assertFalse(registry.snapshot(1).isEmpty());

        registry.releaseGeneration(1);
        assertTrue(registry.snapshot(1).isEmpty());
        assertEquals(java.util.Optional.of(scriptV3), registry.find("calc", "3"));
    }

    @Test
    void rejectsAConflictingCodeVersionWithoutPublishingAPartialGeneration() {
        InMemoryScriptSourceRegistry registry = new InMemoryScriptSourceRegistry();
        ScriptArtifactKey key = new ScriptArtifactKey("calc", "3");
        ResolvedScript original = new ResolvedScript("calc", "3", "groovy", "return 3");
        registry.installGeneration(1, Map.of(key, original));

        assertThrows(IllegalArgumentException.class, () -> registry.installGeneration(2, Map.of(
                key, new ResolvedScript("calc", "3", "groovy", "return 4"))));

        assertEquals(1, registry.currentGeneration());
        assertTrue(registry.snapshot(2).isEmpty());
        assertEquals(java.util.Optional.of(original), registry.find("calc", "3"));
    }

    @Test
    void rollsBackOnlyTheLatestInstalledGeneration() {
        InMemoryScriptSourceRegistry registry = new InMemoryScriptSourceRegistry();
        Map<ScriptArtifactKey, ResolvedScript> first = sources("first", 2);
        Map<ScriptArtifactKey, ResolvedScript> second = sources("second", 2);
        registry.installGeneration(1, first);
        registry.installGeneration(2, second);

        assertThrows(IllegalStateException.class, () -> registry.rollbackLatestGeneration(1));
        registry.rollbackLatestGeneration(2);

        assertEquals(1, registry.currentGeneration());
        assertEquals(first, registry.snapshot());
        assertTrue(registry.snapshot(2).isEmpty());
    }

    @Test
    void concurrentReadersObserveOnlyACompleteOldOrNewCurrentSnapshot() throws Exception {
        InMemoryScriptSourceRegistry registry = new InMemoryScriptSourceRegistry();
        Map<ScriptArtifactKey, ResolvedScript> oldSources = sources("old", 64);
        Map<ScriptArtifactKey, ResolvedScript> newSources = sources("new", 64);
        registry.installGeneration(1, oldSources);
        CountDownLatch start = new CountDownLatch(1);
        Set<Map<ScriptArtifactKey, ResolvedScript>> observed = ConcurrentHashMap.newKeySet();

        try (ExecutorService executor = Executors.newFixedThreadPool(5)) {
            for (int reader = 0; reader < 4; reader++) {
                executor.submit(() -> {
                    start.await();
                    for (int index = 0; index < 2_000; index++) {
                        observed.add(registry.snapshot());
                    }
                    return null;
                });
            }
            executor.submit(() -> {
                start.await();
                registry.installGeneration(2, newSources);
                return null;
            });
            start.countDown();
        }

        assertFalse(observed.isEmpty());
        assertTrue(observed.stream().allMatch(snapshot -> snapshot.equals(oldSources)
                || snapshot.equals(newSources)));
        assertEquals(newSources, registry.snapshot());
    }

    private static Map<ScriptArtifactKey, ResolvedScript> sources(String prefix, int count) {
        java.util.LinkedHashMap<ScriptArtifactKey, ResolvedScript> sources = new java.util.LinkedHashMap<>();
        for (int index = 0; index < count; index++) {
            String code = prefix + index;
            ScriptArtifactKey key = new ScriptArtifactKey(code, "1");
            sources.put(key, new ResolvedScript(code, "1", "groovy", "return " + index));
        }
        return Map.copyOf(sources);
    }
}
