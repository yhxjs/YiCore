/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.VariableDefinition;
import com.yicore.runtime.ir.VariableDirection;
import com.yicore.runtime.value.PlainJsonValues;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DefaultVariableInitializer {
    private static final int MAX_PATH_DEPTH = ExecutionLimits.hardMax().maxDepth();
    private static final int MAX_LIST_SIZE = ExecutionLimits.hardMax().maxIterations();

    private DefaultVariableInitializer() {
    }

    static DefaultExecutionContext initialize(
            List<VariableDefinition> definitions,
            Map<String, Object> input,
            Map<String, Object> metadata
    ) {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("input", PlainJsonValues.mutableMapCopy(input));
        defaults.put("vars", new LinkedHashMap<String, Object>());
        defaults.put("output", new LinkedHashMap<String, Object>());
        Set<String> declaredInputPaths = new HashSet<>();
        List<DefaultVariable> ordered = new ArrayList<>(definitions.size());
        for (VariableDefinition definition : definitions) {
            if (definition.direction() == VariableDirection.INPUT) {
                declaredInputPaths.add(definition.path());
            }
            if (definition.defaultValue() != null) {
                ordered.add(new DefaultVariable(definition, DefaultPath.parse(definition.path())));
            }
        }
        ordered.sort(Comparator.comparingInt((DefaultVariable variable) -> variable.path().depth())
                .thenComparing(variable -> variable.definition().path()));
        for (DefaultVariable variable : ordered) {
            VariableDefinition definition = variable.definition();
            if (definition.direction() == VariableDirection.INPUT
                    && callerBlocksDefault(input, declaredInputPaths, variable.path())) {
                continue;
            }
            setDefaultValue(
                    defaults,
                    variable.path(),
                    PlainJsonValues.mutableCopy(definition.defaultValue())
            );
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> initialInput = (Map<String, Object>) defaults.get("input");
        @SuppressWarnings("unchecked")
        Map<String, Object> initialVariables = (Map<String, Object>) defaults.get("vars");
        @SuppressWarnings("unchecked")
        Map<String, Object> initialOutput = (Map<String, Object>) defaults.get("output");
        DefaultExecutionContext context = new DefaultExecutionContext(initialInput, initialVariables, metadata);
        for (Map.Entry<String, Object> entry : initialOutput.entrySet()) {
            context.set("output." + entry.getKey(), entry.getValue());
        }
        return context;
    }

    private static void setDefaultValue(Map<String, Object> defaults, DefaultPath path, Object value) {
        Object current = defaults.get(path.segments()[0]);
        for (int index = 1; index < path.segments().length - 1; index++) {
            current = defaultChildForWrite(current, path, index);
        }
        writeDefaultChild(current, path, path.segments().length - 1, value);
    }

    @SuppressWarnings("unchecked")
    private static Object defaultChildForWrite(Object current, DefaultPath path, int segmentIndex) {
        String segment = path.segments()[segmentIndex];
        if (current instanceof Map<?, ?> untypedMap) {
            Map<String, Object> map = (Map<String, Object>) untypedMap;
            Object child = map.get(segment);
            if (!isCompatibleDefaultContainer(child, path, segmentIndex + 1)) {
                child = defaultContainer(path, segmentIndex + 1);
                map.put(segment, child);
            }
            return child;
        }
        if (current instanceof List<?> untypedList) {
            List<Object> list = (List<Object>) untypedList;
            int index = path.listIndex(segmentIndex);
            extendDefaultList(list, index);
            Object child = list.get(index);
            if (!isCompatibleDefaultContainer(child, path, segmentIndex + 1)) {
                child = defaultContainer(path, segmentIndex + 1);
                list.set(index, child);
            }
            return child;
        }
        throw new IllegalArgumentException("Cannot traverse scalar default value");
    }

    @SuppressWarnings("unchecked")
    private static void writeDefaultChild(Object current, DefaultPath path, int segmentIndex, Object value) {
        String segment = path.segments()[segmentIndex];
        if (current instanceof Map<?, ?> untypedMap) {
            ((Map<String, Object>) untypedMap).put(segment, value);
            return;
        }
        if (current instanceof List<?> untypedList) {
            List<Object> list = (List<Object>) untypedList;
            int index = path.listIndex(segmentIndex);
            extendDefaultList(list, index);
            list.set(index, value);
            return;
        }
        throw new IllegalArgumentException("Cannot write below scalar default value");
    }

    private static Object defaultContainer(DefaultPath path, int segmentIndex) {
        return path.isListIndex(segmentIndex)
                ? new ArrayList<>()
                : new LinkedHashMap<String, Object>();
    }

    private static boolean isCompatibleDefaultContainer(Object value, DefaultPath path, int segmentIndex) {
        return path.isListIndex(segmentIndex)
                ? value instanceof List<?>
                : value instanceof Map<?, ?>;
    }

    private static void extendDefaultList(List<Object> list, int index) {
        if (index < 0 || index >= MAX_LIST_SIZE) {
            throw new IllegalArgumentException("Default array index exceeds the materialization limit");
        }
        while (list.size() <= index) {
            list.add(null);
        }
    }

    private static boolean isCanonicalListIndex(String segment) {
        if (segment.equals("0")) {
            return true;
        }
        if (segment.isEmpty() || segment.charAt(0) < '1' || segment.charAt(0) > '9') {
            return false;
        }
        for (int index = 1; index < segment.length(); index++) {
            char character = segment.charAt(index);
            if (character < '0' || character > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean callerBlocksDefault(
            Map<String, Object> caller,
            Set<String> declaredInputPaths,
            DefaultPath path
    ) {
        Object current = caller;
        for (int index = 1; index < path.segments().length; index++) {
            String segment = path.segments()[index];
            if (current instanceof Map<?, ?> map) {
                if (!map.containsKey(segment)) {
                    return false;
                }
                current = map.get(segment);
            } else if (current instanceof List<?> list) {
                if (!path.isListIndex(index)) {
                    return true;
                }
                int listIndex = path.listIndex(index);
                if (listIndex >= list.size()) {
                    return false;
                }
                current = list.get(listIndex);
            } else {
                return true;
            }
            if (declaredInputPaths.contains(path.prefixes()[index])) {
                return true;
            }
            if (index < path.segments().length - 1
                    && !isCompatibleDefaultContainer(current, path, index + 1)) {
                return true;
            }
        }
        return false;
    }

    private record DefaultVariable(VariableDefinition definition, DefaultPath path) {
    }

    private record DefaultPath(String[] segments, String[] prefixes, int[] listIndexes) {
        private static DefaultPath parse(String path) {
            String[] segments = path.split("\\.", -1);
            if (segments.length > MAX_PATH_DEPTH) {
                throw new IllegalArgumentException("Default path exceeds the maximum depth");
            }
            String[] prefixes = new String[segments.length];
            int[] listIndexes = new int[segments.length];
            Arrays.fill(listIndexes, -1);
            StringBuilder prefix = new StringBuilder();
            for (int index = 0; index < segments.length; index++) {
                if (index > 0) {
                    prefix.append('.');
                }
                prefix.append(segments[index]);
                prefixes[index] = prefix.toString();
                if (index >= 2 && isCanonicalListIndex(segments[index])) {
                    try {
                        listIndexes[index] = Integer.parseInt(segments[index]);
                    } catch (NumberFormatException exception) {
                        throw new IllegalArgumentException("Default array index is too large", exception);
                    }
                }
            }
            return new DefaultPath(segments, prefixes, listIndexes);
        }

        private int depth() {
            return segments.length;
        }

        private int listIndex(int segmentIndex) {
            int index = listIndexes[segmentIndex];
            if (index < 0) {
                throw new IllegalArgumentException(
                        "Default array index must use canonical non-negative ASCII form");
            }
            return index;
        }

        private boolean isListIndex(int segmentIndex) {
            return listIndexes[segmentIndex] >= 0;
        }
    }
}
