/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public record ComponentContract(
        Set<String> readPaths,
        Set<String> writePaths,
        Map<String, Object> configSchema
) {
    public ComponentContract {
        readPaths = immutablePaths(readPaths, "readPaths");
        writePaths = immutablePaths(writePaths, "writePaths");
        configSchema = PlainJsonValues.immutableMapCopy(configSchema);
    }

    private static Set<String> immutablePaths(Set<String> paths, String name) {
        TreeSet<String> sorted = new TreeSet<>();
        Set<String> source = paths == null ? Set.of() : paths;
        for (String path : source) {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException(name + " must not contain blank paths");
            }
            sorted.add(path);
        }
        return Collections.unmodifiableSet(sorted);
    }
}
