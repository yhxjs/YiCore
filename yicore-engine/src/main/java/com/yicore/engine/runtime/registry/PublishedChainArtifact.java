/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.runtime.ir.IrDocument;

import java.util.Objects;

/** Decoded immutable chain version loaded from {@code yc_chain_version}. */
public final class PublishedChainArtifact {
    private final ChainArtifactKey key;
    private final String irJson;
    private final String compiledHash;
    private final IrDocument document;

    public PublishedChainArtifact(ChainArtifactKey key, String irJson, String compiledHash,
                                  IrDocument document) {
        this.key = Objects.requireNonNull(key, "key");
        this.irJson = requireText(irJson, "irJson");
        this.compiledHash = requireText(compiledHash, "compiledHash");
        this.document = Objects.requireNonNull(document, "document");
    }

    public ChainArtifactKey key() {
        return key;
    }

    public String chainCode() {
        return key.chainCode();
    }

    public String version() {
        return key.version();
    }

    public String irJson() {
        return irJson;
    }

    public String compiledHash() {
        return compiledHash;
    }

    public IrDocument document() {
        return document;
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
        if (!(other instanceof PublishedChainArtifact that)) {
            return false;
        }
        return key.equals(that.key)
                && irJson.equals(that.irJson)
                && compiledHash.equals(that.compiledHash)
                && document.equals(that.document);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key, irJson, compiledHash, document);
    }

    @Override
    public String toString() {
        return "PublishedChainArtifact[" + key + ", compiledHash=" + compiledHash + "]";
    }
}
