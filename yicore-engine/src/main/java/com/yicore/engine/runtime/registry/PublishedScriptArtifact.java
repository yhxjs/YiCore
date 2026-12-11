/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.script.host.source.ResolvedScript;

import java.util.Objects;

/** Immutable script version loaded from {@code yc_script_version}. */
public final class PublishedScriptArtifact {
    private final ScriptArtifactKey key;
    private final String language;
    private final String source;
    private final String sourceHash;

    public PublishedScriptArtifact(ScriptArtifactKey key, String language, String source,
                                   String sourceHash) {
        this.key = Objects.requireNonNull(key, "key");
        this.language = requireText(language, "language");
        this.source = requireText(source, "source");
        this.sourceHash = requireText(sourceHash, "sourceHash");
    }

    public ScriptArtifactKey key() {
        return key;
    }

    public String scriptCode() {
        return key.scriptCode();
    }

    public String version() {
        return key.version();
    }

    public String language() {
        return language;
    }

    public String source() {
        return source;
    }

    public String sourceHash() {
        return sourceHash;
    }

    public ResolvedScript toResolvedScript() {
        return new ResolvedScript(scriptCode(), version(), language(), source());
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PublishedScriptArtifact that)) {
            return false;
        }
        return key.equals(that.key)
                && language.equals(that.language)
                && source.equals(that.source)
                && sourceHash.equals(that.sourceHash);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key, language, source, sourceHash);
    }

    @Override
    public String toString() {
        return "PublishedScriptArtifact[" + key + ", language=" + language + "]";
    }
}
