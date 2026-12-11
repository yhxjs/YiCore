/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record NormalizedComponentNode(
        String nodeId,
        String componentCode,
        ComponentConfig typedConfig,
        Map<String, Object> canonicalConfig,
        ResiliencePolicy resilience,
        Map<String, String> outputMap,
        boolean skipActionFailure
) {
    public NormalizedComponentNode {
        nodeId = requireText(nodeId, "nodeId");
        componentCode = requireText(componentCode, "componentCode");
        typedConfig = Objects.requireNonNull(typedConfig, "typedConfig");
        canonicalConfig = PlainJsonValues.immutableMapCopy(canonicalConfig);
        resilience = Objects.requireNonNull(resilience, "resilience");
        outputMap = Map.copyOf(new LinkedHashMap<>(Objects.requireNonNullElse(outputMap, Map.of())));
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
