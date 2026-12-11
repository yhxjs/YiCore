/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class ContextPath {
    private final List<String> segments;

    private ContextPath(List<String> segments) {
        this.segments = List.copyOf(segments);
    }

    public static ContextPath parse(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Context path must not be blank");
        }
        List<String> segments = Arrays.asList(path.split("\\.", -1));
        if (segments.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Context path must not contain blank segments");
        }
        return new ContextPath(segments);
    }

    public static boolean overlaps(String first, String second) {
        ContextPath left = parse(first);
        ContextPath right = parse(second);
        int commonLength = Math.min(left.segments.size(), right.segments.size());
        return left.segments.subList(0, commonLength).equals(right.segments.subList(0, commonLength));
    }

    public String namespace() {
        return segments.getFirst();
    }

    public int size() {
        return segments.size();
    }

    void validateListIndexes(Map<String, Object> root) {
        Object current = root;
        for (String segment : segments) {
            if (current instanceof Map<?, ?> map) {
                if (!map.containsKey(segment)) {
                    return;
                }
                current = map.get(segment);
                continue;
            }
            if (current instanceof List<?> list) {
                int index = listIndex(segment, list.size());
                if (index < 0) {
                    return;
                }
                current = list.get(index);
                continue;
            }
            return;
        }
    }

    public Object get(Map<String, Object> root) {
        Object current = root;
        for (String segment : segments) {
            current = child(current, segment);
            if (current == MissingValue.INSTANCE) {
                return null;
            }
        }
        return current;
    }

    public boolean contains(Map<String, Object> root) {
        Object current = root;
        for (String segment : segments) {
            current = child(current, segment);
            if (current == MissingValue.INSTANCE) {
                return false;
            }
        }
        return true;
    }

    public void set(Map<String, Object> root, Object value) {
        Object current = root;
        for (int index = 0; index < segments.size() - 1; index++) {
            String segment = segments.get(index);
            String nextSegment = segments.get(index + 1);
            current = childForWrite(current, segment, nextSegment);
        }
        writeChild(current, segments.getLast(), value);
    }

    private static Object child(Object current, String segment) {
        if (current instanceof Map<?, ?> map) {
            return map.containsKey(segment) ? map.get(segment) : MissingValue.INSTANCE;
        }
        if (current instanceof List<?> list) {
            int index = listIndex(segment, list.size());
            return index < 0 ? MissingValue.INSTANCE : list.get(index);
        }
        return MissingValue.INSTANCE;
    }

    @SuppressWarnings("unchecked")
    private static Object childForWrite(Object current, String segment, String nextSegment) {
        if (current instanceof Map<?, ?> untypedMap) {
            Map<String, Object> map = (Map<String, Object>) untypedMap;
            if (!map.containsKey(segment) || map.get(segment) == null) {
                Object child = isIndex(nextSegment) ? new ArrayList<>() : new java.util.LinkedHashMap<String, Object>();
                map.put(segment, child);
                return child;
            }
            Object child = map.get(segment);
            if (child instanceof Map<?, ?> || child instanceof List<?>) {
                return child;
            }
            throw new IllegalArgumentException("Cannot traverse scalar context value");
        }
        if (current instanceof List<?> untypedList) {
            List<Object> list = (List<Object>) untypedList;
            int index = requiredListIndex(segment, list.size());
            Object child = list.get(index);
            if (child == null) {
                child = isIndex(nextSegment) ? new ArrayList<>() : new java.util.LinkedHashMap<String, Object>();
                list.set(index, child);
            }
            if (child instanceof Map<?, ?> || child instanceof List<?>) {
                return child;
            }
            throw new IllegalArgumentException("Cannot traverse scalar context value");
        }
        throw new IllegalArgumentException("Cannot traverse scalar context value");
    }

    @SuppressWarnings("unchecked")
    private static void writeChild(Object current, String segment, Object value) {
        if (current instanceof Map<?, ?> untypedMap) {
            ((Map<String, Object>) untypedMap).put(segment, value);
            return;
        }
        if (current instanceof List<?> untypedList) {
            List<Object> list = (List<Object>) untypedList;
            list.set(requiredListIndex(segment, list.size()), value);
            return;
        }
        throw new IllegalArgumentException("Cannot write below scalar context value");
    }

    private static int requiredListIndex(String segment, int size) {
        int index = listIndex(segment, size);
        if (index < 0) {
            throw new IllegalArgumentException("Context array index is invalid");
        }
        return index;
    }

    private static int listIndex(String segment, int size) {
        if (!isCanonicalIndex(segment)) {
            throw new IllegalArgumentException("Context array index must use canonical non-negative ASCII form");
        }
        final int index;
        try {
            index = Integer.parseInt(segment);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Context array index is too large");
        }
        return index < size ? index : -1;
    }

    private static boolean isIndex(String segment) {
        return isCanonicalIndex(segment);
    }

    private static boolean isCanonicalIndex(String segment) {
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

    private enum MissingValue {
        INSTANCE
    }
}
