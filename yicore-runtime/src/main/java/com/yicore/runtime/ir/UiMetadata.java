/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

public record UiMetadata(
        Map<String, UiPosition> positions,
        Map<String, String> notes,
        List<String> collapsedNodeIds,
        UiViewport viewport,
        List<UiTextAnnotation> annotations
) {
    private static final UiViewport DEFAULT_VIEWPORT = new UiViewport(0, 0, 1);

    public UiMetadata {
        positions = positions == null ? Map.of() : Map.copyOf(positions);
        notes = notes == null ? Map.of() : Map.copyOf(notes);
        collapsedNodeIds = collapsedNodeIds == null ? List.of() : List.copyOf(collapsedNodeIds);
        viewport = viewport == null ? DEFAULT_VIEWPORT : viewport;
        annotations = annotations == null ? List.of() : List.copyOf(annotations);
        if (collapsedNodeIds.size() != new HashSet<>(collapsedNodeIds).size()) {
            throw new IllegalArgumentException("collapsedNodeIds must not contain duplicates");
        }
    }

    public static UiMetadata empty() {
        return new UiMetadata(Map.of(), Map.of(), List.of(), DEFAULT_VIEWPORT, List.of());
    }

    boolean isEmpty() {
        return positions.isEmpty()
                && notes.isEmpty()
                && collapsedNodeIds.isEmpty()
                && annotations.isEmpty()
                && DEFAULT_VIEWPORT.equals(viewport);
    }
}
