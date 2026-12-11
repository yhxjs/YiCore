/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.ir.NodeType;

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;

final class NodeCompileHandlerRegistry {
    private final EnumMap<NodeType, NodeCompileHandler> handlers;

    NodeCompileHandlerRegistry(Collection<? extends NodeCompileHandler> handlers) {
        if (handlers == null) {
            throw new IllegalArgumentException("Compile handlers are required");
        }
        EnumMap<NodeType, NodeCompileHandler> indexed = new EnumMap<>(NodeType.class);
        for (NodeCompileHandler handler : handlers) {
            if (handler == null) {
                throw new IllegalArgumentException("Compile handler is required");
            }
            NodeType type = handler.type();
            if (type == null) {
                throw new IllegalArgumentException("Compile handler type is required");
            }
            if (indexed.putIfAbsent(type, handler) != null) {
                throw new IllegalArgumentException("Duplicate compile handler: " + type);
            }
        }
        EnumSet<NodeType> missing = EnumSet.allOf(NodeType.class);
        missing.removeAll(indexed.keySet());
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Missing compile handlers: " + missing);
        }
        this.handlers = new EnumMap<>(indexed);
    }

    NodeCompileHandler handler(NodeType type) {
        if (type == null) {
            throw new IllegalArgumentException("Node type is required");
        }
        return handlers.get(type);
    }

    int size() {
        return handlers.size();
    }
}
