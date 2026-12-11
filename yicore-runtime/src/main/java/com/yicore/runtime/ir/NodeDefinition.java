/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record NodeDefinition(
        String id,
        NodeType type,
        String name,
        List<NodeDefinition> children,
        NodeDefinition body,
        NodeDefinition condition,
        NodeDefinition thenBranch,
        NodeDefinition elseBranch,
        @JsonSerialize(using = OrderedCasesSerializer.class)
        @JsonDeserialize(using = OrderedCasesDeserializer.class)
        Map<String, NodeDefinition> cases,
        NodeDefinition defaultCase,
        NodeDefinition catchBody,
        NodeDefinition finallyBody,
        List<String> catchMatch,
        String catchAs,
        String component,
        Map<String, Object> config,
        ResiliencePolicy resilience,
        String whenMode,
        String failurePolicy,
        Object times,
        String iterablePath,
        String itemVar,
        String indexVar,
        Map<String, String> inputMap,
        Map<String, String> outputMap,
        String haltStatus,
        String haltMessage,
        String language,
        ScriptReference scriptRef,
        Map<String, Object> extensions,
        ComponentReference componentRef
) {
    public NodeDefinition {
        children = children == null ? List.of() : List.copyOf(children);
        cases = cases == null || cases.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(cases));
        catchMatch = catchMatch == null ? List.of() : List.copyOf(catchMatch);
        config = config == null ? Map.of() : Map.copyOf(config);
        inputMap = inputMap == null ? Map.of() : Map.copyOf(inputMap);
        outputMap = outputMap == null ? Map.of() : Map.copyOf(outputMap);
        if (extensions != null && !extensions.isEmpty()) {
            throw new IllegalArgumentException("extensions must be empty for IR 1.1");
        }
        extensions = Map.of();
    }

}
