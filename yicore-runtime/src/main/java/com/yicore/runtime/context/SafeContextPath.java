/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.context;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Parsed executable context path restricted to {@code $.property[index].property}.
 * Property identifiers use ASCII {@code [A-Za-z_][A-Za-z0-9_]*}; indexes use
 * canonical non-negative ASCII decimal form ({@code 0} or {@code [1-9][0-9]*}).
 */
public final class SafeContextPath {
    public static final int MAX_LENGTH = 1_024;

    private final String source;
    private final List<Segment> segments;

    private SafeContextPath(String source, List<Segment> segments) {
        this.source = source;
        this.segments = List.copyOf(segments);
    }

    public static SafeContextPath parse(String path) {
        if (path == null || path.length() > MAX_LENGTH || !path.startsWith("$.") || path.length() == 2) {
            throw invalid();
        }
        List<Segment> segments = new ArrayList<>();
        int position = 2;
        while (position < path.length()) {
            int propertyStart = position;
            if (!isIdentifierStart(path.charAt(position))) {
                throw invalid();
            }
            position++;
            while (position < path.length() && isIdentifierPart(path.charAt(position))) {
                position++;
            }
            segments.add(new PropertySegment(path.substring(propertyStart, position)));

            while (position < path.length() && path.charAt(position) == '[') {
                int indexStart = ++position;
                while (position < path.length() && isAsciiDigit(path.charAt(position))) {
                    position++;
                }
                if (indexStart == position || position >= path.length() || path.charAt(position) != ']') {
                    throw invalid();
                }
                String index = path.substring(indexStart, position++);
                if (!isCanonicalIndex(index)) {
                    throw invalid();
                }
                segments.add(new IndexSegment(index));
            }

            if (position == path.length()) {
                break;
            }
            if (path.charAt(position++) != '.' || position == path.length()) {
                throw invalid();
            }
        }
        return new SafeContextPath(path, segments);
    }

    public Object read(ContextSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Context snapshot must not be null");
        }
        return read(snapshot.values());
    }

    public Object read(ReadOnlyContext context) {
        if (context == null) {
            throw new IllegalArgumentException("Context must not be null");
        }
        if (context instanceof ContextSnapshot snapshot) {
            return read(snapshot);
        }
        return context.get(contextPath());
    }

    public Object read(Map<String, Object> root) {
        Object current = root;
        for (Segment segment : segments) {
            if (segment instanceof PropertySegment property) {
                if (!(current instanceof Map<?, ?> map) || !map.containsKey(property.name())) {
                    return null;
                }
                current = map.get(property.name());
                continue;
            }
            IndexSegment index = (IndexSegment) segment;
            if (!(current instanceof List<?> list)) {
                return null;
            }
            int position = index.asInt();
            if (position < 0 || position >= list.size()) {
                return null;
            }
            current = list.get(position);
        }
        return current;
    }

    public String value() {
        return source;
    }

    private String contextPath() {
        StringBuilder result = new StringBuilder();
        for (Segment segment : segments) {
            if (!result.isEmpty()) {
                result.append('.');
            }
            result.append(segment.value());
        }
        return result.toString();
    }

    private static boolean isIdentifierStart(char value) {
        return value >= 'A' && value <= 'Z' || value >= 'a' && value <= 'z' || value == '_';
    }

    private static boolean isIdentifierPart(char value) {
        return isIdentifierStart(value) || isAsciiDigit(value);
    }

    private static boolean isAsciiDigit(char value) {
        return value >= '0' && value <= '9';
    }

    private static boolean isCanonicalIndex(String value) {
        return "0".equals(value) || value.charAt(0) >= '1' && value.charAt(0) <= '9';
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid safe context path");
    }

    private sealed interface Segment permits PropertySegment, IndexSegment {
        String value();
    }

    private record PropertySegment(String name) implements Segment {
        @Override
        public String value() {
            return name;
        }
    }

    private record IndexSegment(String value) implements Segment {
        int asInt() {
            if (value.length() > 10) {
                return -1;
            }
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException failure) {
                return -1;
            }
        }
    }
}
