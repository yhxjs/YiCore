/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable authoritative closure used to build one runtime registry generation.
 * Executable chains contain only the current published roots and their fixed
 * child references; scripts also include source versions retained by history.
 */
public record PublishedReferenceClosure(
        Map<ChainArtifactKey, PublishedChainArtifact> chains,
        Map<ScriptArtifactKey, PublishedScriptArtifact> scripts,
        Map<String, RegistryIdentity> publishedRoots,
        Map<String, RegistryIdentity> deployedRoots,
        Map<String, RegistryIdentity> environmentRoots
) {
    public PublishedReferenceClosure(Map<ChainArtifactKey, PublishedChainArtifact> chains,
            Map<ScriptArtifactKey, PublishedScriptArtifact> scripts, Map<String, RegistryIdentity> publishedRoots) {
        this(chains, scripts, publishedRoots, Map.of(), Map.of());
    }

    public PublishedReferenceClosure(Map<ChainArtifactKey, PublishedChainArtifact> chains,
            Map<ScriptArtifactKey, PublishedScriptArtifact> scripts, Map<String, RegistryIdentity> publishedRoots,
            Map<String, RegistryIdentity> deployedRoots) {
        this(chains, scripts, publishedRoots, deployedRoots, Map.of());
    }

    public PublishedReferenceClosure {
        chains = copyChains(chains);
        scripts = copyScripts(scripts);
        publishedRoots = copyRoots(publishedRoots);
        deployedRoots = copyDeployedRoots(deployedRoots);
        environmentRoots = copyEnvironmentRoots(environmentRoots);
    }

    private static Map<ChainArtifactKey, PublishedChainArtifact> copyChains(
            Map<ChainArtifactKey, PublishedChainArtifact> source) {
        Objects.requireNonNull(source, "chains");
        Map<ChainArtifactKey, PublishedChainArtifact> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            ChainArtifactKey identity = Objects.requireNonNull(key, "chain key");
            PublishedChainArtifact artifact = Objects.requireNonNull(value, "chain artifact");
            if (!identity.equals(artifact.key())) {
                throw new IllegalArgumentException("chain key does not match artifact identity");
            }
            copy.put(identity, artifact);
        });
        return Map.copyOf(copy);
    }

    private static Map<ScriptArtifactKey, PublishedScriptArtifact> copyScripts(
            Map<ScriptArtifactKey, PublishedScriptArtifact> source) {
        Objects.requireNonNull(source, "scripts");
        Map<ScriptArtifactKey, PublishedScriptArtifact> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            ScriptArtifactKey identity = Objects.requireNonNull(key, "script key");
            PublishedScriptArtifact artifact = Objects.requireNonNull(value, "script artifact");
            if (!identity.equals(artifact.key())) {
                throw new IllegalArgumentException("script key does not match artifact identity");
            }
            copy.put(identity, artifact);
        });
        return Map.copyOf(copy);
    }

    private static Map<String, RegistryIdentity> copyRoots(Map<String, RegistryIdentity> source) {
        Objects.requireNonNull(source, "publishedRoots");
        Map<String, RegistryIdentity> copy = new LinkedHashMap<>();
        source.forEach((code, identity) -> {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("published root code must not be blank");
            }
            RegistryIdentity value = Objects.requireNonNull(identity, "published root identity");
            if (!code.equals(value.resourceCode())) {
                throw new IllegalArgumentException("published root key does not match identity");
            }
            copy.put(code, value);
        });
        return Map.copyOf(copy);
    }

    private static Map<String, RegistryIdentity> copyDeployedRoots(Map<String, RegistryIdentity> source) {
        Objects.requireNonNull(source, "deployedRoots");
        Map<String, RegistryIdentity> copy = new LinkedHashMap<>();
        source.forEach((key, identity) -> {
            RegistryIdentity value = Objects.requireNonNull(identity, "deployed root identity");
            if (!key.equals(exactKey(value.resourceCode(), value.version()))) {
                throw new IllegalArgumentException("deployed root key does not match identity");
            }
            copy.put(key, value);
        });
        return Map.copyOf(copy);
    }

    private static Map<String, RegistryIdentity> copyEnvironmentRoots(Map<String, RegistryIdentity> source) {
        Objects.requireNonNull(source, "environmentRoots");
        Map<String, RegistryIdentity> copy = new LinkedHashMap<>();
        source.forEach((key, identity) -> copy.put(
                Objects.requireNonNull(key, "environment root key"),
                Objects.requireNonNull(identity, "environment root identity")));
        return Map.copyOf(copy);
    }

    public static String exactKey(String code, String version) {
        return code + "@" + version;
    }

    public static String environmentKey(String environment, String code) {
        return environment + Character.toString(0) + code;
    }
}
