/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.script.host.source.ResolvedScript;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Copy-on-write source registry. A generation is visible as one immutable map;
 * older generations remain available until explicitly released.
 */
public final class InMemoryScriptSourceRegistry implements ScriptSourceRegistry {
    private final AtomicReference<State> state = new AtomicReference<>(State.empty());

    @Override
    public void installGeneration(long generation, Map<ScriptArtifactKey, ResolvedScript> sources) {
        if (generation <= 0) {
            throw new IllegalArgumentException("generation must be positive");
        }
        Map<ScriptArtifactKey, ResolvedScript> candidate = immutableSources(sources);
        for (;;) {
            State current = state.get();
            if (generation <= current.currentGeneration()) {
                throw new IllegalArgumentException("generation must increase monotonically");
            }
            validateNoConflicts(current, candidate);
            TreeMap<Long, Map<ScriptArtifactKey, ResolvedScript>> generations =
                    new TreeMap<>(current.generations());
            generations.put(generation, candidate);
            long currentGeneration = Math.max(current.currentGeneration(), generation);
            State next = new State(currentGeneration, immutableGenerations(generations));
            if (state.compareAndSet(current, next)) {
                return;
            }
        }
    }

    @Override
    public Map<ScriptArtifactKey, ResolvedScript> snapshot(long generation) {
        Map<ScriptArtifactKey, ResolvedScript> snapshot = state.get().generations().get(generation);
        return snapshot == null ? Map.of() : snapshot;
    }

    @Override
    public Map<ScriptArtifactKey, ResolvedScript> snapshot() {
        return snapshot(currentGeneration());
    }

    @Override
    public void releaseGeneration(long generation) {
        if (generation <= 0) {
            return;
        }
        for (;;) {
            State current = state.get();
            if (generation == current.currentGeneration()
                    || !current.generations().containsKey(generation)) {
                return;
            }
            TreeMap<Long, Map<ScriptArtifactKey, ResolvedScript>> generations =
                    new TreeMap<>(current.generations());
            generations.remove(generation);
            State next = new State(current.currentGeneration(), immutableGenerations(generations));
            if (state.compareAndSet(current, next)) {
                return;
            }
        }
    }

    @Override
    public void rollbackLatestGeneration(long generation) {
        if (generation <= 0) {
            throw new IllegalArgumentException("generation must be positive");
        }
        for (;;) {
            State current = state.get();
            if (generation != current.currentGeneration()
                    || !current.generations().containsKey(generation)) {
                throw new IllegalStateException("only the latest installed generation can be rolled back");
            }
            TreeMap<Long, Map<ScriptArtifactKey, ResolvedScript>> generations =
                    new TreeMap<>(current.generations());
            generations.remove(generation);
            long previousGeneration = generations.isEmpty() ? 0 : generations.lastKey();
            State next = new State(previousGeneration, immutableGenerations(generations));
            if (state.compareAndSet(current, next)) {
                return;
            }
        }
    }

    @Override
    public long currentGeneration() {
        return state.get().currentGeneration();
    }

    @Override
    public Optional<ResolvedScript> find(String scriptCode, String version) {
        if (scriptCode == null || scriptCode.isBlank()
                || version == null || version.isBlank()
                || "latest".equalsIgnoreCase(version)) {
            return Optional.empty();
        }
        ScriptArtifactKey key;
        try {
            key = new ScriptArtifactKey(scriptCode, version);
        } catch (IllegalArgumentException invalidVersion) {
            return Optional.empty();
        }
        State snapshot = state.get();
        for (Map<ScriptArtifactKey, ResolvedScript> generation :
                snapshot.generations().descendingMap().values()) {
            ResolvedScript source = generation.get(key);
            if (source != null) {
                return Optional.of(copy(source));
            }
        }
        return Optional.empty();
    }

    private static Map<ScriptArtifactKey, ResolvedScript> immutableSources(
            Map<ScriptArtifactKey, ResolvedScript> sources) {
        Objects.requireNonNull(sources, "sources");
        LinkedHashMap<ScriptArtifactKey, ResolvedScript> copy = new LinkedHashMap<>();
        for (Map.Entry<ScriptArtifactKey, ResolvedScript> entry : sources.entrySet()) {
            ScriptArtifactKey key = Objects.requireNonNull(entry.getKey(), "source key");
            ResolvedScript value = Objects.requireNonNull(entry.getValue(), "source");
            if (!key.scriptCode().equals(value.scriptCode()) || !key.version().equals(value.version())) {
                throw new IllegalArgumentException("source key does not match ResolvedScript identity: " + key);
            }
            copy.put(key, copy(value));
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void validateNoConflicts(
            State current, Map<ScriptArtifactKey, ResolvedScript> candidate) {
        for (Map<ScriptArtifactKey, ResolvedScript> existing : current.generations().values()) {
            for (Map.Entry<ScriptArtifactKey, ResolvedScript> entry : candidate.entrySet()) {
                ResolvedScript previous = existing.get(entry.getKey());
                if (previous != null && !sameSource(previous, entry.getValue())) {
                    throw new IllegalArgumentException(
                            "conflicting script source for " + entry.getKey());
                }
            }
        }
    }

    private static boolean sameSource(ResolvedScript left, ResolvedScript right) {
        return left.scriptCode().equals(right.scriptCode())
                && left.version().equals(right.version())
                && left.language().equals(right.language())
                && left.script().equals(right.script());
    }

    private static ResolvedScript copy(ResolvedScript source) {
        return new ResolvedScript(source.scriptCode(), source.version(), source.language(), source.script());
    }

    private static NavigableMap<Long, Map<ScriptArtifactKey, ResolvedScript>> immutableGenerations(
            TreeMap<Long, Map<ScriptArtifactKey, ResolvedScript>> generations) {
        TreeMap<Long, Map<ScriptArtifactKey, ResolvedScript>> copy = new TreeMap<>();
        for (Map.Entry<Long, Map<ScriptArtifactKey, ResolvedScript>> entry : generations.entrySet()) {
            copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableNavigableMap(copy);
    }

    private record State(long currentGeneration,
                         NavigableMap<Long, Map<ScriptArtifactKey, ResolvedScript>> generations) {
        private static State empty() {
            return new State(0, Collections.unmodifiableNavigableMap(new TreeMap<>()));
        }
    }
}
