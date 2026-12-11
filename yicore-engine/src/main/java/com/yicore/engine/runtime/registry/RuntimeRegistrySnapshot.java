/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.script.host.source.ResolvedScript;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Atomic immutable view of the chain and script registries. */
public record RuntimeRegistrySnapshot(
        long generation,
        Map<String, CompiledChain> publishedChains,
        Map<String, CompiledChain> deployedChains,
        Map<ScriptArtifactKey, ResolvedScript> scriptSources,
        Map<String, RegistryIdentity> identities,
        Map<String, RegistryIdentity> deployedIdentities,
        Map<String, RegistryIdentity> environmentRoots
) {
    public RuntimeRegistrySnapshot(long generation, Map<String, CompiledChain> publishedChains,
            Map<ScriptArtifactKey, ResolvedScript> scriptSources, Map<String, RegistryIdentity> identities) {
        this(generation, publishedChains, Map.of(), scriptSources, identities, Map.of(), Map.of());
    }

    public RuntimeRegistrySnapshot(long generation, Map<String, CompiledChain> publishedChains,
            Map<String, CompiledChain> deployedChains, Map<ScriptArtifactKey, ResolvedScript> scriptSources,
            Map<String, RegistryIdentity> identities, Map<String, RegistryIdentity> deployedIdentities) {
        this(generation, publishedChains, deployedChains, scriptSources, identities, deployedIdentities, Map.of());
    }

    public RuntimeRegistrySnapshot {
        if (generation < 0) {
            throw new IllegalArgumentException("generation must not be negative");
        }
        publishedChains = copyChains(publishedChains);
        deployedChains = copyChains(deployedChains);
        scriptSources = copyScripts(scriptSources);
        identities = Map.copyOf(Objects.requireNonNull(identities, "identities"));
        deployedIdentities = Map.copyOf(Objects.requireNonNull(deployedIdentities, "deployedIdentities"));
        environmentRoots = Map.copyOf(Objects.requireNonNull(environmentRoots, "environmentRoots"));
    }

    public static RuntimeRegistrySnapshot empty() {
        return new RuntimeRegistrySnapshot(0, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    private static Map<String, CompiledChain> copyChains(Map<String, CompiledChain> source) {
        Objects.requireNonNull(source, "publishedChains");
        Map<String, CompiledChain> copy = new LinkedHashMap<>();
        source.forEach((code, chain) -> {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("published chain code must not be blank");
            }
            copy.put(code, Objects.requireNonNull(chain, "published chain"));
        });
        return Map.copyOf(copy);
    }

    private static Map<ScriptArtifactKey, ResolvedScript> copyScripts(
            Map<ScriptArtifactKey, ResolvedScript> source) {
        Objects.requireNonNull(source, "scriptSources");
        Map<ScriptArtifactKey, ResolvedScript> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(
                Objects.requireNonNull(key, "script key"),
                Objects.requireNonNull(value, "script source")));
        return Map.copyOf(copy);
    }
}
