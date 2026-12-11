/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.script.host.source.ResolvedScript;
import com.yicore.script.host.source.ScriptSourceResolver;

import java.util.Map;

/** Exact, generation-aware source registry used by ScriptHost execution. */
public interface ScriptSourceRegistry extends ScriptSourceResolver {
    void installGeneration(long generation, Map<ScriptArtifactKey, ResolvedScript> sources);

    Map<ScriptArtifactKey, ResolvedScript> snapshot(long generation);

    Map<ScriptArtifactKey, ResolvedScript> snapshot();

    void releaseGeneration(long generation);

    /** Removes an installed latest generation before it is published by the chain registry. */
    void rollbackLatestGeneration(long generation);

    long currentGeneration();
}
