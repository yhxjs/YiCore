/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.condition.ConditionExpression;
import com.yicore.runtime.condition.SwitchSelector;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import com.yicore.runtime.ir.ScriptReference;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public record CompiledNode(
        String sourceNodeId,
        NodeType type,
        List<CompiledNode> children,
        CompiledNode body,
        CompiledNode condition,
        CompiledNode thenBranch,
        CompiledNode elseBranch,
        Map<String, CompiledNode> cases,
        CompiledNode defaultCase,
        CompiledNode catchBody,
        CompiledNode finallyBody,
        List<String> catchMatch,
        String catchAs,
        String componentCode,
        ComponentKind componentKind,
        RuntimeComponent component,
        Map<String, Object> config,
        ResiliencePolicy resilience,
        String whenMode,
        String failurePolicy,
        Object times,
        String iterablePath,
        String itemVar,
        String indexVar,
        String chainCode,
        String chainVersion,
        CompiledChain childChain,
        Map<String, String> inputMap,
        Map<String, String> outputMap,
        String haltStatus,
        String haltMessage,
        String language,
        ScriptReference scriptRef,
        Map<String, Object> extensions,
        Set<String> readPaths,
        Set<String> writePaths,
        ConditionExpression conditionExpression,
        SwitchSelector switchSelector,
        String breakTargetId,
        ComponentInvocation componentInvocation
) {
    public CompiledNode {
        children = children == null ? List.of() : List.copyOf(children);
        cases = immutableNodeMap(cases);
        catchMatch = catchMatch == null ? List.of() : List.copyOf(catchMatch);
        config = PlainJsonValues.immutableMapCopy(config);
        times = PlainJsonValues.immutableCopy(times);
        inputMap = immutableStringMap(inputMap);
        outputMap = immutableStringMap(outputMap);
        extensions = PlainJsonValues.immutableMapCopy(extensions);
        readPaths = immutablePaths(readPaths);
        writePaths = immutablePaths(writePaths);
    }

    private static Map<String, CompiledNode> immutableNodeMap(Map<String, CompiledNode> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static Map<String, String> immutableStringMap(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static Set<String> immutablePaths(Set<String> source) {
        if (source == null || source.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new TreeSet<>(source));
    }
}
