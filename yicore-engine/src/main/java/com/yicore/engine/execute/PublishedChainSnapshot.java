/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.runtime.registry.RegistryIdentity;
import com.yicore.engine.runtime.registry.RuntimeRegistryLease;
import com.yicore.runtime.compile.CompiledChain;

import java.util.Objects;

/** Immutable identity and compiled artifact pinned for one execution. */
public final class PublishedChainSnapshot {
    private final CompiledChain chain;
    private final RegistryIdentity identity;
    private final long generation;

    public PublishedChainSnapshot(
            CompiledChain chain, RegistryIdentity identity, long generation) {
        this.chain = Objects.requireNonNull(chain, "chain");
        this.identity = Objects.requireNonNull(identity, "identity");
        if (!chain.code().equals(identity.resourceCode())
                || !chain.version().equals(identity.version())) {
            throw new IllegalArgumentException("published chain identity does not match artifact");
        }
        if (generation < 0) {
            throw new IllegalArgumentException("generation must not be negative");
        }
        this.generation = generation;
    }

    public static PublishedChainSnapshot from(RuntimeRegistryLease lease) {
        Objects.requireNonNull(lease, "lease");
        return new PublishedChainSnapshot(lease.chain(), lease.identity(), lease.generation());
    }

    public CompiledChain chain() {
        return chain;
    }

    public RegistryIdentity identity() {
        return identity;
    }

    public long generation() {
        return generation;
    }

    public String chainCode() {
        return identity.resourceCode();
    }

    public String chainVersion() {
        return identity.version();
    }

    public String compiledHash() {
        return identity.hash();
    }

}
