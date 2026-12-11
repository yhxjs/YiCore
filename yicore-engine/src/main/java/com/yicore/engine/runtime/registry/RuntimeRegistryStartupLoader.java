/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.RuntimeCompiler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Loads one complete authoritative registry generation at startup or reconcile time. */
public final class RuntimeRegistryStartupLoader implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(RuntimeRegistryStartupLoader.class);

    private final PublishedReferenceClosureBuilder closureBuilder;
    private final RuntimeCompiler compiler;
    private final RuntimeRegistryCoordinator coordinator;

    public RuntimeRegistryStartupLoader(
            PublishedReferenceClosureBuilder closureBuilder,
            RuntimeCompiler compiler,
            RuntimeRegistryCoordinator coordinator
    ) {
        this.closureBuilder = Objects.requireNonNull(closureBuilder, "closureBuilder");
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    /** Rebuilds and atomically installs the current database-authoritative state. */
    public synchronized RuntimeRegistrySnapshot loadAuthoritativeState() {
        try {
            PublishedReferenceClosure closure = Objects.requireNonNull(
                    closureBuilder.build(), "closureBuilder result");
            Map<String, CompiledChain> compiledRoots = compileRoots(closure);
            Map<String, CompiledChain> deployedRoots = compileDeployedRoots(closure);
            Map<ScriptArtifactKey, com.yicore.script.host.source.ResolvedScript> scripts =
                    new LinkedHashMap<>();
            closure.scripts().forEach((key, artifact) -> scripts.put(key, artifact.toResolvedScript()));
            RuntimeRegistryCoordinator.Candidate candidate = new RuntimeRegistryCoordinator.Candidate(
                    compiledRoots, deployedRoots, scripts, closure.publishedRoots(), closure.deployedRoots(), closure.environmentRoots());
            coordinator.replace(candidate);
            return coordinator.snapshot();
        } catch (RuntimeException failure) {
            if (failure instanceof EnginePlatformException) {
                throw failure;
            }
            throw new EnginePlatformException(
                    EngineErrorCode.REGISTRY_UNAVAILABLE,
                    "authoritative runtime registry rebuild failed",
                    failure);
        }
    }

    /** 当前进程内快照（不触发重建）；供对账守卫在指纹未变化时直接返回。 */
    public RuntimeRegistrySnapshot snapshot() {
        return coordinator.snapshot();
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            loadAuthoritativeState();
        } catch (RuntimeException failure) {
            log.error("Runtime registry startup load failed; instance remains not ready: {}",
                    failure.getMessage(), failure);
        }
    }

    private Map<String, CompiledChain> compileRoots(PublishedReferenceClosure closure) {
        Map<String, CompiledChain> compiled = new LinkedHashMap<>();
        for (RegistryIdentity identity : closure.publishedRoots().values()) {
            ChainArtifactKey key = new ChainArtifactKey(identity.resourceCode(), identity.version());
            PublishedChainArtifact artifact = closure.chains().get(key);
            if (artifact == null) {
                throw unavailable("published root artifact is missing: " + key);
            }
            CompiledChain chain = compiler.compile(artifact.document());
            if (chain == null
                    || !identity.resourceCode().equals(chain.code())
                    || !identity.version().equals(chain.version())
                    || !artifact.compiledHash().equals(chain.semanticHash())) {
                throw unavailable("compiled published root identity/hash mismatch: " + key);
            }
            compiled.put(identity.resourceCode(), chain);
        }
        return compiled;
    }

    private Map<String, CompiledChain> compileDeployedRoots(PublishedReferenceClosure closure) {
        Map<String, CompiledChain> compiled = new LinkedHashMap<>();
        for (Map.Entry<String, RegistryIdentity> entry : closure.deployedRoots().entrySet()) {
            RegistryIdentity identity = entry.getValue();
            ChainArtifactKey key = new ChainArtifactKey(identity.resourceCode(), identity.version());
            PublishedChainArtifact artifact = closure.chains().get(key);
            if (artifact == null) throw unavailable("deployed root artifact is missing: " + key);
            CompiledChain chain = compiler.compile(artifact.document());
            if (chain == null || !identity.resourceCode().equals(chain.code())
                    || !identity.version().equals(chain.version()) || !identity.hash().equals(chain.semanticHash())) {
                throw unavailable("compiled deployed root identity/hash mismatch: " + key);
            }
            compiled.put(entry.getKey(), chain);
        }
        return compiled;
    }

    private static EnginePlatformException unavailable(String message) {
        return new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, message);
    }
}
