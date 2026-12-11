/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import java.util.Objects;

/** Immutable identity attached to one published registry resource. */
public record RegistryIdentity(String resourceCode, String version, String hash,
                               long governanceRevision) {
    public RegistryIdentity {
        resourceCode = requireText(resourceCode, "resourceCode");
        version = requireText(version, "version");
        hash = requireText(hash, "hash");
        if (governanceRevision < 0) {
            throw new IllegalArgumentException("governanceRevision must not be negative");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
