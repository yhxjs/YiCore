/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import com.yicore.runtime.value.PlainJsonValues;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.ir.MergePolicy;
import com.yicore.runtime.ir.VariableDefinition;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ContextMerger {
    private ContextMerger() {
    }

    /**
     * 按分支序号合并写集，先完成冲突检查及暂存，再一次性应用到父上下文。
     * 只允许写入 vars/output；自定义策略收到隔离的只读值，失败不会部分修改父上下文。
     * 调用方须在分支结束后独占父上下文执行合并，本方法不提供跨调用同步。
     */
    public static void merge(
            MutableContext parent,
            List<ContextPatch> patches,
            List<VariableDefinition> variableDefinitions,
            ContextMergeStrategyRegistry customStrategies
    ) {
        if (parent == null) {
            throw new IllegalArgumentException("Parent context must not be null");
        }
        Map<String, VariableDefinition> definitions = definitionsByPath(variableDefinitions);
        Map<String, List<BranchValue>> writesByPath = orderedWrites(patches);
        validateWritePaths(parent, writesByPath.keySet());
        Map<String, Object> mergedWrites = new LinkedHashMap<>();
        ContextMergeStrategyRegistry strategies = Objects.requireNonNull(customStrategies, "customStrategies");
        for (Map.Entry<String, List<BranchValue>> entry : writesByPath.entrySet()) {
            String path = entry.getKey();
            List<BranchValue> values = entry.getValue();
            VariableDefinition definition = definitions.get(path);
            MergePolicy policy = definition == null ? MergePolicy.REJECT : definition.mergePolicy();
            Object value = values.size() == 1
                    ? values.getFirst().value()
                    : mergeValues(path, values, policy, definition, strategies);
            try {
                mergedWrites.put(path, PlainJsonValues.mutableCopy(value));
            } catch (IllegalArgumentException exception) {
                throw conflict("Merged value is not JSON-compatible for path '" + path + "'");
            }
        }
        applyAtomically(parent, mergedWrites);
    }

    private static Map<String, VariableDefinition> definitionsByPath(List<VariableDefinition> definitions) {
        Map<String, VariableDefinition> byPath = new LinkedHashMap<>();
        if (definitions == null) {
            return byPath;
        }
        for (VariableDefinition definition : definitions) {
            if (definition != null && definition.path() != null) {
                byPath.put(definition.path(), definition);
            }
        }
        return byPath;
    }

    private static Map<String, List<BranchValue>> orderedWrites(List<ContextPatch> patches) {
        List<ContextPatch> orderedPatches = new ArrayList<>(patches == null ? List.of() : patches);
        orderedPatches.sort(Comparator.comparingInt(ContextPatch::branchIndex));
        Set<Integer> branchIndexes = new HashSet<>();
        Map<String, List<BranchValue>> writesByPath = new LinkedHashMap<>();
        for (ContextPatch patch : orderedPatches) {
            if (patch == null) {
                continue;
            }
            if (!branchIndexes.add(patch.branchIndex())) {
                throw conflict("Duplicate branch index: " + patch.branchIndex());
            }
            for (Map.Entry<String, Object> write : patch.writes().entrySet()) {
                writesByPath.computeIfAbsent(write.getKey(), ignored -> new ArrayList<>())
                        .add(new BranchValue(patch.branchNodeId(), patch.branchIndex(), write.getValue()));
            }
        }
        return writesByPath;
    }

    private static Object mergeValues(
            String path,
            List<BranchValue> values,
            MergePolicy policy,
            VariableDefinition definition,
            ContextMergeStrategyRegistry customStrategies
    ) {
        return switch (policy) {
            case REJECT -> throw conflict("Conflicting branch writes for path '" + path + "'");
            case FIRST -> values.getFirst().value();
            case LAST -> values.getLast().value();
            case LIST -> values.stream().map(BranchValue::value).toList();
            case SUM -> sum(path, values);
            case MIN -> extremum(path, values, true);
            case MAX -> extremum(path, values, false);
            case CUSTOM -> custom(path, values, definition, customStrategies);
        };
    }

    private static BigDecimal sum(String path, List<BranchValue> values) {
        BigDecimal result = BigDecimal.ZERO;
        for (BranchValue value : values) {
            if (!(value.value() instanceof Number number)) {
                throw conflict("Merge policy SUM requires numbers for path '" + path + "'");
            }
            result = result.add(decimal(number));
        }
        return result;
    }

    private static Object extremum(String path, List<BranchValue> values, boolean minimum) {
        Object selected = values.getFirst().value();
        for (int index = 1; index < values.size(); index++) {
            Object candidate = values.get(index).value();
            int comparison = compare(path, selected, candidate);
            if ((minimum && comparison > 0) || (!minimum && comparison < 0)) {
                selected = candidate;
            }
        }
        return selected;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int compare(String path, Object left, Object right) {
        if (left instanceof Number leftNumber && right instanceof Number rightNumber) {
            return decimal(leftNumber).compareTo(decimal(rightNumber));
        }
        if (left == null || right == null || left.getClass() != right.getClass() || !(left instanceof Comparable)) {
            throw conflict("Merge values are not comparable for path '" + path + "'");
        }
        try {
            return ((Comparable) left).compareTo(right);
        } catch (RuntimeException exception) {
            throw conflict("Merge values are not comparable for path '" + path + "'");
        }
    }

    private static Object custom(
            String path,
            List<BranchValue> values,
            VariableDefinition definition,
            ContextMergeStrategyRegistry customStrategies
    ) {
        String strategyName = definition == null ? null : definition.customStrategy();
        if (!customStrategies.contains(strategyName)) {
            throw conflict("Custom merge strategy '" + strategyName
                    + "' is not registered for path '" + path + "'");
        }
        ContextMergeStrategy strategy = customStrategies.require(strategyName);
        List<BranchValue> isolatedValues = values.stream()
                .map(value -> new BranchValue(
                        value.branchNodeId(),
                        value.branchIndex(),
                        PlainJsonValues.immutableCopy(value.value())
                ))
                .toList();
        try {
            return strategy.merge(path, isolatedValues);
        } catch (RuntimeException exception) {
            throw new RuntimeFailure(
                    ErrorCodes.RUNTIME_WRITE_CONFLICT,
                    "Custom merge strategy failed for path '" + path + "'",
                    exception
            );
        }
    }

    private static BigDecimal decimal(Number number) {
        if (number instanceof BigDecimal decimal) {
            return decimal;
        }
        if (number instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long) {
            return BigDecimal.valueOf(number.longValue());
        }
        if (number instanceof Float || number instanceof Double) {
            if (!Double.isFinite(number.doubleValue())) {
                throw conflict("Merge number must be finite");
            }
            return BigDecimal.valueOf(number.doubleValue());
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException exception) {
            throw conflict("Merge value is not a decimal number");
        }
    }

    private static void validateWritePaths(MutableContext parent, Set<String> paths) {
        if (!(parent instanceof DefaultExecutionContext defaultParent)) {
            throw conflict("Parent context does not support atomic branch writes");
        }
        Map<String, Object> parentValues = defaultParent.snapshot().mutableValues();
        List<String> orderedPaths = new ArrayList<>(paths);
        for (String path : orderedPaths) {
            ContextPath contextPath = validateWritablePath(path);
            try {
                contextPath.validateListIndexes(parentValues);
            } catch (IllegalArgumentException exception) {
                throw conflict("Invalid branch write path '" + path + "'");
            }
        }
        orderedPaths.sort(String::compareTo);
        for (int index = 0; index < orderedPaths.size(); index++) {
            String ancestor = orderedPaths.get(index);
            for (int candidateIndex = index + 1; candidateIndex < orderedPaths.size(); candidateIndex++) {
                String descendant = orderedPaths.get(candidateIndex);
                if (ContextPath.overlaps(ancestor, descendant)) {
                    throw conflict("Conflicting branch write paths '" + ancestor + "' and '" + descendant + "'");
                }
            }
        }
    }

    private static void applyAtomically(MutableContext parent, Map<String, Object> mergedWrites) {
        if (!(parent instanceof DefaultExecutionContext defaultParent)) {
            throw conflict("Parent context does not support atomic branch writes");
        }
        DefaultExecutionContext staged = DefaultExecutionContext.branch(
                defaultParent.snapshot(), "merge-transaction", 0
        );
        for (Map.Entry<String, Object> write : mergedWrites.entrySet()) {
            try {
                staged.set(write.getKey(), write.getValue());
            } catch (IllegalArgumentException exception) {
                throw conflict("Cannot apply branch write path '" + write.getKey() + "'");
            }
        }
        defaultParent.applyWritableNamespaces(staged, mergedWrites.keySet());
    }

    private static ContextPath validateWritablePath(String path) {
        ContextPath contextPath;
        try {
            contextPath = ContextPath.parse(path);
        } catch (IllegalArgumentException exception) {
            throw conflict("Invalid branch write path '" + path + "'");
        }
        if (contextPath.size() < 2
                || !(contextPath.namespace().equals("vars") || contextPath.namespace().equals("output"))) {
            throw conflict("Branch write path is not writable: '" + path + "'");
        }
        return contextPath;
    }

    private static RuntimeFailure conflict(String message) {
        return new RuntimeFailure(ErrorCodes.RUNTIME_WRITE_CONFLICT, message);
    }
}
