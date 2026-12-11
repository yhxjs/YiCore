/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.registry.ChainRegistry;
import com.yicore.script.host.source.ResolvedScript;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Coordinates atomic chain/script generation replacement and execution leases. */
public final class RuntimeRegistryCoordinator {
    private final ScriptSourceRegistry scripts;
    private final ChainRegistry chains;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<Long, Integer> leaseCounts = new ConcurrentHashMap<>();
    // 退役代际的最后一个租约关闭后释放，受同一写锁保护。
    private final Set<Long> retiredGenerations = ConcurrentHashMap.newKeySet();
    private RuntimeRegistrySnapshot snapshot = RuntimeRegistrySnapshot.empty();
    private boolean ready;

    public RuntimeRegistryCoordinator(ScriptSourceRegistry scripts, ChainRegistry chains) {
        this.scripts = Objects.requireNonNull(scripts, "scripts");
        this.chains = Objects.requireNonNull(chains, "chains");
    }

    public void replace(Candidate candidate) {
        Objects.requireNonNull(candidate, "candidate");
        lock.writeLock().lock();
        boolean previousReadiness = ready;
        try {
            RuntimeRegistrySnapshot next = candidate.snapshot(snapshot.generation() + 1);
            validate(next);
            boolean scriptGenerationInstalled = false;
            try {
                scripts.installGeneration(next.generation(), next.scriptSources());
                scriptGenerationInstalled = true;
                chains.replaceAllPublished(next.publishedChains().values());
                long previousGeneration = snapshot.generation();
                snapshot = next;
                ready = true;
                if (previousGeneration > 0) {
                    if (leaseCounts.containsKey(previousGeneration)) {
                        retiredGenerations.add(previousGeneration);
                    } else {
                        scripts.releaseGeneration(previousGeneration);
                    }
                }
            } catch (RuntimeException failure) {
                if (scriptGenerationInstalled) {
                    scripts.rollbackLatestGeneration(next.generation());
                }
                ready = previousReadiness;
                throw failure;
            }
        } catch (RuntimeException failure) {
            ready = previousReadiness;
            throw failure;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public RuntimeRegistrySnapshot snapshot() {
        lock.readLock().lock();
        try {
            return snapshot;
        } finally {
            lock.readLock().unlock();
        }
    }

    public boolean readiness() {
        lock.readLock().lock();
        try {
            return ready;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Marks the instance unavailable after an authoritative rebuild failed. */
    public void markNotReady() {
        lock.writeLock().lock();
        try {
            ready = false;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public RuntimeRegistryLease acquirePublished(String chainCode) {
        lock.readLock().lock();
        try {
            if (!ready) {
                throw unavailable("runtime registry is not ready");
            }
            CompiledChain chain = snapshot.publishedChains().get(chainCode);
            RegistryIdentity identity = snapshot.identities().get(chainCode);
            if (chain == null || identity == null) {
                throw unavailable("published chain is not available: " + chainCode);
            }
            long generation = snapshot.generation();
            leaseCounts.merge(generation, 1, Integer::sum);
            return new Lease(generation, chain, identity);
        } finally {
            lock.readLock().unlock();
        }
    }

    public RuntimeRegistryLease acquirePublished(String chainCode, String version) {
        lock.readLock().lock();
        try {
            if (!ready) throw unavailable("runtime registry is not ready");
            String key = PublishedReferenceClosure.exactKey(chainCode, version);
            CompiledChain chain = snapshot.deployedChains().get(key);
            RegistryIdentity identity = snapshot.deployedIdentities().get(key);
            if (chain == null || identity == null) throw unavailable("deployed chain version is not available: " + key);
            long generation = snapshot.generation();
            leaseCounts.merge(generation, 1, Integer::sum);
            return new Lease(generation, chain, identity);
        } finally {
            lock.readLock().unlock();
        }
    }

    public RuntimeRegistryLease acquireDeployed(String environmentCode, String chainCode) {
        lock.readLock().lock();
        try {
            if (!ready) throw unavailable("runtime registry is not ready");
            RegistryIdentity identity = snapshot.environmentRoots().get(
                    PublishedReferenceClosure.environmentKey(environmentCode, chainCode));
            if (identity == null) throw unavailable("flow is not deployed to environment: " + environmentCode);
            String key = PublishedReferenceClosure.exactKey(chainCode, identity.version());
            CompiledChain chain = snapshot.deployedChains().get(key);
            if (chain == null || !identity.hash().equals(chain.semanticHash()))
                throw unavailable("deployed chain artifact is not available: " + key);
            long generation = snapshot.generation();
            leaseCounts.merge(generation, 1, Integer::sum);
            return new Lease(generation, chain, identity);
        } finally {
            lock.readLock().unlock();
        }
    }

    private void release(long generation) {
        // 无锁递减：leaseCounts 本身线程安全，仍有剩余租约时（绝大多数 release）
        // 完全不取写锁，避免执行完成路径与发布路径在写锁上互相放大等待。
        Integer remaining = leaseCounts.compute(generation, (key, count) ->
                count == null ? null : count <= 1 ? null : count - 1);
        if (remaining != null) {
            return;
        }
        // 计数归零才进写锁：确认代际已过期且无人重新领取后释放脚本资源；
        // 移除退役标记后只释放一次；replace 已即时释放的代际没有标记。
        lock.writeLock().lock();
        try {
            if (generation != snapshot.generation()
                    && !leaseCounts.containsKey(generation)
                    && retiredGenerations.remove(generation)) {
                scripts.releaseGeneration(generation);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static void validate(RuntimeRegistrySnapshot candidate) {
        for (Map.Entry<String, CompiledChain> entry : candidate.publishedChains().entrySet()) {
            CompiledChain chain = entry.getValue();
            if (!entry.getKey().equals(chain.code())) {
                throw new IllegalArgumentException("chain map key does not match compiled chain");
            }
            RegistryIdentity identity = candidate.identities().get(entry.getKey());
            if (identity == null || !chain.version().equals(identity.version())) {
                throw new IllegalArgumentException("chain identity is missing or mismatched");
            }
        }
        for (Map.Entry<String, CompiledChain> entry : candidate.deployedChains().entrySet()) {
            CompiledChain chain = entry.getValue();
            if (!entry.getKey().equals(PublishedReferenceClosure.exactKey(chain.code(), chain.version()))) {
                throw new IllegalArgumentException("deployed chain key does not match compiled identity");
            }
            RegistryIdentity identity = candidate.deployedIdentities().get(entry.getKey());
            if (identity == null || !chain.code().equals(identity.resourceCode())
                    || !chain.version().equals(identity.version()) || !chain.semanticHash().equals(identity.hash())) {
                throw new IllegalArgumentException("deployed chain identity is missing or mismatched");
            }
        }
    }

    private static EnginePlatformException unavailable(String message) {
        return new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, message);
    }

    public record Candidate(Map<String, CompiledChain> publishedChains,
                            Map<String, CompiledChain> deployedChains,
                            Map<ScriptArtifactKey, ResolvedScript> scriptSources,
                            Map<String, RegistryIdentity> identities,
                            Map<String, RegistryIdentity> deployedIdentities,
                            Map<String, RegistryIdentity> environmentRoots) {
        public Candidate(Map<String, CompiledChain> publishedChains,
                Map<ScriptArtifactKey, ResolvedScript> scriptSources, Map<String, RegistryIdentity> identities) {
            this(publishedChains, Map.of(), scriptSources, identities, Map.of(), Map.of());
        }

        public Candidate(Map<String, CompiledChain> publishedChains, Map<String, CompiledChain> deployedChains,
                Map<ScriptArtifactKey, ResolvedScript> scriptSources, Map<String, RegistryIdentity> identities,
                Map<String, RegistryIdentity> deployedIdentities) {
            this(publishedChains, deployedChains, scriptSources, identities, deployedIdentities, Map.of());
        }

        public Candidate {
            publishedChains = Map.copyOf(Objects.requireNonNull(publishedChains, "publishedChains"));
            deployedChains = Map.copyOf(Objects.requireNonNull(deployedChains, "deployedChains"));
            scriptSources = Map.copyOf(Objects.requireNonNull(scriptSources, "scriptSources"));
            identities = Map.copyOf(Objects.requireNonNull(identities, "identities"));
            deployedIdentities = Map.copyOf(Objects.requireNonNull(deployedIdentities, "deployedIdentities"));
            environmentRoots = Map.copyOf(Objects.requireNonNull(environmentRoots, "environmentRoots"));
        }

        private RuntimeRegistrySnapshot snapshot(long generation) {
            return new RuntimeRegistrySnapshot(generation, publishedChains, deployedChains, scriptSources,
                    identities, deployedIdentities, environmentRoots);
        }
    }

    private final class Lease implements RuntimeRegistryLease {
        private final long generation;
        private final CompiledChain chain;
        private final RegistryIdentity identity;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Lease(long generation, CompiledChain chain, RegistryIdentity identity) {
            this.generation = generation;
            this.chain = chain;
            this.identity = identity;
        }

        @Override
        public long generation() {
            return generation;
        }

        @Override
        public CompiledChain chain() {
            return chain;
        }

        @Override
        public RegistryIdentity identity() {
            return identity;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                release(generation);
            }
        }
    }
}
