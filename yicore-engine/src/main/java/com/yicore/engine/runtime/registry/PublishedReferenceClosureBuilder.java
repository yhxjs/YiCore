/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ScriptReference;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Builds the complete database-authoritative chain and script closure. */
public final class PublishedReferenceClosureBuilder {
    private final PublishedRootEligibility rootEligibility;
    private final PublishedArtifactLoader artifacts;
    private final com.yicore.engine.component.ComponentArtifactRepository components;
    private final JdbcTemplate jdbc;

    public PublishedReferenceClosureBuilder(PublishedRootEligibility rootEligibility, PublishedArtifactLoader artifacts,
                                            com.yicore.engine.component.ComponentArtifactRepository components) {
        this(rootEligibility, artifacts, components, null);
    }

    public PublishedReferenceClosureBuilder(PublishedRootEligibility rootEligibility, PublishedArtifactLoader artifacts,
            com.yicore.engine.component.ComponentArtifactRepository components, JdbcTemplate jdbc) {
        this.rootEligibility = Objects.requireNonNull(rootEligibility, "rootEligibility");
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
        this.components = Objects.requireNonNull(components, "components");
        this.jdbc = jdbc;
    }

    public PublishedReferenceClosure build() {
        State state = new State();
        List<YcChain> roots = safeList(rootEligibility.findEligibleRoots());
        preloadClosure(roots, state);
        for (YcChain root : roots) {
            collectRoot(root, state);
        }
        if (jdbc != null) {
            for (DeployedRoot root : deployedRoots()) collectDeployedRoot(root, state);
        }
        // Private implementations need their exact script dependencies even before a flow consumes them.
        // They are deliberately absent from publishedRoots and cannot be called as public flows.
        for (ChainArtifactKey key : components.publishedImplementations()) {
            PublishedChainArtifact artifact = loadChain(key, null, state);
            collectExecutableChain(key, artifact, 0, artifact.document().limits().maxDepth(), new ArrayDeque<>(), state);
        }
        return new PublishedReferenceClosure(state.chains, state.scripts, state.publishedRoots, state.deployedRoots, state.environmentRoots);
    }

    private List<DeployedRoot> deployedRoots() {
        return jdbc.query("""
                SELECT d.environment_code, c.chain_name, d.version_no, d.compiled_hash
                FROM yc_flow_deployment d
                JOIN yc_chain c ON c.id = d.chain_id AND c.enable = 1 AND c.del_flag = '0'
                JOIN yc_chain_version v ON v.chain_id = d.chain_id AND v.version_no = d.version_no
                    AND v.compiled_hash = d.compiled_hash
                WHERE d.deploy_status = 'DEPLOYED'
                ORDER BY d.environment_code, c.chain_name, d.version_no
                """, (r, i) -> new DeployedRoot(r.getString(1), r.getString(2), r.getString(3), r.getString(4)));
    }

    private void collectDeployedRoot(DeployedRoot root, State state) {
        ChainArtifactKey key = new ChainArtifactKey(root.code(), root.version());
        PublishedChainArtifact artifact = loadChain(key, root.hash(), state);
        collectExecutableChain(key, artifact, 0, artifact.document().limits().maxDepth(), new ArrayDeque<>(), state);
        String exactKey = PublishedReferenceClosure.exactKey(root.code(), root.version());
        RegistryIdentity identity = new RegistryIdentity(root.code(), root.version(), root.hash(), 0L);
        RegistryIdentity previous = state.deployedRoots.putIfAbsent(exactKey, identity);
        if (previous != null && !previous.equals(identity)) throw failure("conflicting deployed root: " + key);
        state.environmentRoots.put(PublishedReferenceClosure.environmentKey(root.environment(), root.code()), identity);
    }

    private void preloadClosure(List<YcChain> roots, State state) {
        if (roots == null || roots.isEmpty()) {
            return;
        }
        java.util.Set<ChainArtifactKey> initialChainKeys = new java.util.LinkedHashSet<>();
        for (YcChain root : roots) {
            if (root != null && root.getChainName() != null && !root.getChainName().isBlank()
                    && root.getPublishedVersionNo() != null && root.getPublishedVersionNo() > 0) {
                initialChainKeys.add(new ChainArtifactKey(
                        root.getChainName(), Integer.toString(root.getPublishedVersionNo())));
            }
        }
        if (initialChainKeys.isEmpty()) {
            return;
        }

        java.util.Set<ScriptArtifactKey> scriptKeys = new java.util.LinkedHashSet<>();

        Map<ChainArtifactKey, PublishedChainArtifact> loaded = artifacts.loadChains(initialChainKeys);
        if (loaded != null && !loaded.isEmpty()) {
            state.preloadedChains.putAll(loaded);
            for (PublishedChainArtifact artifact : loaded.values()) {
                if (artifact == null || artifact.document() == null || artifact.document().chain() == null) {
                    continue;
                }
                walkNodes(artifact.document().chain().root(), node -> {
                    if (node.type() == NodeType.SCRIPT && node.scriptRef() != null) {
                        ScriptReference ref = node.scriptRef();
                        if (ref.scriptCode() != null && !ref.scriptCode().isBlank()
                                && ref.version() != null && !ref.version().isBlank()) {
                            try {
                                scriptKeys.add(new ScriptArtifactKey(ref.scriptCode(), ref.version()));
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                });
            }
        }

        if (!scriptKeys.isEmpty()) {
            Map<ScriptArtifactKey, PublishedScriptArtifact> loadedScripts = artifacts.loadScripts(scriptKeys);
            if (loadedScripts != null && !loadedScripts.isEmpty()) {
                state.preloadedScripts.putAll(loadedScripts);
            }
        }
    }

    private void collectRoot(YcChain root, State state) {
        if (root == null || root.getChainName() == null || root.getChainName().isBlank()
                || root.getPublishedVersionNo() == null || root.getPublishedVersionNo() <= 0) {
            throw failure("eligible published root identity is invalid");
        }
        ChainArtifactKey key = new ChainArtifactKey(
                root.getChainName(), Integer.toString(root.getPublishedVersionNo()));
        PublishedChainArtifact artifact = loadChain(key, null, state);
        String hash = artifact.compiledHash();
        RegistryIdentity identity = new RegistryIdentity(
                key.chainCode(), key.version(), hash,
                root.getRegistryRevision());
        RegistryIdentity existing = state.publishedRoots.putIfAbsent(key.chainCode(), identity);
        if (existing != null && !existing.equals(identity)) {
            throw failure("duplicate published root: " + key.chainCode());
        }
        int maxDepth = artifact.document().limits().maxDepth();
        collectExecutableChain(key, artifact, 0, maxDepth, new ArrayDeque<>(), state);
    }

    private void collectExecutableChain(
            ChainArtifactKey key,
            PublishedChainArtifact loaded,
            int depth,
            int maxDepth,
            Deque<ChainArtifactKey> path,
            State state
    ) {
        if (depth > maxDepth) {
            throw failure("published chain reference depth exceeded at " + key);
        }
        if (path.contains(key)) {
            throw failure("published chain reference cycle detected at " + key);
        }
        PublishedChainArtifact artifact = loaded != null ? loaded : state.chains.get(key);
        boolean alreadyCollected = artifact != null && loaded == null;
        if (artifact == null) {
            artifact = loadChain(key, null, state);
        }
        PublishedChainArtifact existing = state.chains.putIfAbsent(key, artifact);
        if (existing != null && !existing.equals(artifact)) {
            throw failure("conflicting chain artifact: " + key);
        }
        if (alreadyCollected) {
            return;
        }

        path.addLast(key);
        try {
            walkNodes(artifact.document().chain().root(), node -> {
                if (node.type() == NodeType.SCRIPT) {
                    collectScriptReference(node, state);
                } else if (node.type() == NodeType.COMPONENT_REF) {
                    var ref = node.componentRef();
                    var component = ref == null ? null : components.resolve(ref.code(), ref.version());
                    if (component == null) throw failure("published component version is unavailable");
                    var implementation = component.implementation().chain();
                    collectExecutableChain(new ChainArtifactKey(implementation.code(), implementation.version()),
                            null, depth + 1, maxDepth, path, state);
                }
            });
        } finally {
            path.removeLast();
        }
    }

    private void collectScriptReference(NodeDefinition node, State state) {
        ScriptReference reference = node.scriptRef();
        if (reference == null || reference.scriptCode() == null || reference.scriptCode().isBlank()
                || reference.version() == null || reference.version().isBlank()
                || node.language() == null || node.language().isBlank()) {
            throw failure("SCRIPT node requires exact source identity and language: " + node.id());
        }
        ScriptArtifactKey key;
        try {
            key = new ScriptArtifactKey(reference.scriptCode(), reference.version());
        } catch (IllegalArgumentException invalid) {
            throw failure("SCRIPT node requires an exact positive version: " + node.id(), invalid);
        }
        PublishedScriptArtifact artifact = state.scripts.get(key);
        if (artifact == null) {
            artifact = loadScript(key, null, state);
        }
        mergeScript(artifact, node.language(), state);
    }

    private PublishedChainArtifact loadChain(ChainArtifactKey key, String expectedHash, State state) {
        PublishedChainArtifact artifact = state.preloadedChains.get(key);
        if (artifact == null || (expectedHash != null && !expectedHash.isBlank() && !expectedHash.equals(artifact.compiledHash()))) {
            artifact = expectedHash == null || expectedHash.isBlank()
                    ? artifacts.loadChain(key.chainCode(), key.version())
                    : artifacts.loadChain(key.chainCode(), key.version(), expectedHash);
        }
        if (artifact == null) {
            throw failure("published chain artifact is missing: " + key);
        }
        if (!key.equals(artifact.key())) {
            throw failure("published chain artifact identity mismatch: " + key);
        }
        return artifact;
    }

    private PublishedScriptArtifact loadScript(ScriptArtifactKey key, String expectedHash, State state) {
        PublishedScriptArtifact artifact = state.preloadedScripts.get(key);
        if (artifact == null || (expectedHash != null && !expectedHash.isBlank() && !expectedHash.equals(artifact.sourceHash()))) {
            artifact = expectedHash == null || expectedHash.isBlank()
                    ? artifacts.loadScript(key.scriptCode(), key.version())
                    : artifacts.loadScript(key.scriptCode(), key.version(), expectedHash);
        }
        if (artifact == null) {
            throw failure("published script artifact is missing: " + key);
        }
        if (!key.equals(artifact.key())) {
            throw failure("published script artifact identity mismatch: " + key);
        }
        return artifact;
    }

    private static void mergeScript(
            PublishedScriptArtifact artifact,
            String expectedLanguage,
            State state
    ) {
        if (expectedLanguage != null && !expectedLanguage.equals(artifact.language())) {
            throw failure("published script language mismatch: " + artifact.key());
        }
        PublishedScriptArtifact existing = state.scripts.putIfAbsent(artifact.key(), artifact);
        if (existing != null && !existing.equals(artifact)) {
            throw failure("conflicting script artifact: " + artifact.key());
        }
    }

    private static void walkNodes(NodeDefinition node, java.util.function.Consumer<NodeDefinition> action) {
        if (node == null) {
            return;
        }
        action.accept(node);
        node.children().forEach(child -> walkNodes(child, action));
        walkNodes(node.body(), action);
        walkNodes(node.condition(), action);
        walkNodes(node.thenBranch(), action);
        walkNodes(node.elseBranch(), action);
        node.cases().values().forEach(child -> walkNodes(child, action));
        walkNodes(node.defaultCase(), action);
        walkNodes(node.catchBody(), action);
        walkNodes(node.finallyBody(), action);
    }

    private static <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static EnginePlatformException failure(String message) {
        return failure(message, null);
    }

    private static EnginePlatformException failure(String message, Throwable cause) {
        return new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, message, cause);
    }

    private static final class State {
        private final Map<ChainArtifactKey, PublishedChainArtifact> preloadedChains = new LinkedHashMap<>();
        private final Map<ScriptArtifactKey, PublishedScriptArtifact> preloadedScripts = new LinkedHashMap<>();
        private final Map<ChainArtifactKey, PublishedChainArtifact> chains = new LinkedHashMap<>();
        private final Map<ScriptArtifactKey, PublishedScriptArtifact> scripts = new LinkedHashMap<>();
        private final Map<String, RegistryIdentity> publishedRoots = new LinkedHashMap<>();
        private final Map<String, RegistryIdentity> deployedRoots = new LinkedHashMap<>();
        private final Map<String, RegistryIdentity> environmentRoots = new LinkedHashMap<>();
    }

    private record DeployedRoot(String environment, String code, String version, String hash) { }
}
