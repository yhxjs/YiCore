/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.contract.FieldSchema;
import java.util.Map;
import java.util.Objects;

/** Immutable public contract included in the semantic hash of the calling release. */
public record ComponentInvocation(String code, String version, FieldSchema input, FieldSchema output) {
    public ComponentInvocation {
        if (code == null || code.isBlank() || version == null || version.isBlank()) throw new IllegalArgumentException("Component identity is required");
        Objects.requireNonNull(input, "input"); Objects.requireNonNull(output, "output");
        if (!input.isObject() || !output.isObject()) throw new IllegalArgumentException("Component contracts must be objects");
        if (java.util.stream.Stream.concat(input.propertyNames().stream(), output.propertyNames().stream())
                .anyMatch(name -> name.contains("."))) throw new IllegalArgumentException("Public field names cannot contain dots");
    }

    public Map<String, Object> semanticValue() {
        return Map.of("code", code, "version", version, "schemaVersion", FieldSchema.VERSION,
                "input", input.definition(), "output", output.definition());
    }
}
