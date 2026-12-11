/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public final class InMemoryChainRegistry implements ChainRegistry {
    private final AtomicReference<State> state = new AtomicReference<>(State.empty());

    @Override
    public CompiledChain get(String chainCode, String version) {
        return state.get().chains().get(key(chainCode, version));
    }

    @Override
    public CompiledChain getPublished(String chainCode) {
        String validatedCode = keyPart(chainCode, "chainCode");
        State snapshot = state.get();
        String version = snapshot.publishedVersions().get(validatedCode);
        return version == null ? null : snapshot.chains().get(key(validatedCode, version));
    }

    @Override
    public void publish(CompiledChain chain) {
        CompiledChain published = Objects.requireNonNull(chain, "chain");
        String code = keyPart(published.code(), "chain.code");
        String version = keyPart(published.version(), "chain.version");
        String key = key(code, version);

        while (true) {
            State current = state.get();
            Map<String, CompiledChain> chains = new LinkedHashMap<>(current.chains());
            chains.put(key, published);
            Map<String, String> publishedVersions = new LinkedHashMap<>(current.publishedVersions());
            publishedVersions.put(code, version);
            State updated = new State(Map.copyOf(chains), Map.copyOf(publishedVersions));
            if (state.compareAndSet(current, updated)) {
                return;
            }
        }
    }

    @Override
    public void unload(String chainCode) {
        String code = keyPart(chainCode, "chainCode");
        while (true) {
            State current = state.get();
            String prefix = code + '@';
            Map<String, CompiledChain> chains = new LinkedHashMap<>(current.chains());
            chains.keySet().removeIf(key -> key.startsWith(prefix));
            Map<String, String> publishedVersions = new LinkedHashMap<>(current.publishedVersions());
            publishedVersions.remove(code);
            State updated = new State(Map.copyOf(chains), Map.copyOf(publishedVersions));
            if (state.compareAndSet(current, updated)) {
                return;
            }
        }
    }

    @Override
    public void replaceAllPublished(Collection<CompiledChain> published) {
        List<CompiledChain> snapshot = List.copyOf(Objects.requireNonNull(published, "published"));
        Map<String, CompiledChain> chains = new LinkedHashMap<>();
        Map<String, String> publishedVersions = new LinkedHashMap<>();
        Set<String> codes = new HashSet<>();
        for (CompiledChain replacement : snapshot) {
            String code = keyPart(replacement.code(), "chain.code");
            String version = keyPart(replacement.version(), "chain.version");
            String chainKey = key(code, version);
            if (!chains.containsKey(chainKey) && codes.add(code)) {
                chains.put(chainKey, replacement);
                publishedVersions.put(code, version);
                continue;
            }
            throw new IllegalArgumentException("Duplicate published chain identity for code '" + code + "'");
        }
        State replacement = new State(Map.copyOf(chains), Map.copyOf(publishedVersions));
        while (true) {
            State current = state.get();
            if (state.compareAndSet(current, replacement)) {
                return;
            }
        }
    }

    private static String key(String chainCode, String version) {
        return keyPart(chainCode, "chainCode") + '@' + keyPart(version, "version");
    }

    private static String keyPart(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.indexOf('@') >= 0) {
            throw new IllegalArgumentException(name + " must not contain '@'");
        }
        return value;
    }

    private record State(
            Map<String, CompiledChain> chains,
            Map<String, String> publishedVersions
    ) {
        private static State empty() {
            return new State(Map.of(), Map.of());
        }
    }
}
