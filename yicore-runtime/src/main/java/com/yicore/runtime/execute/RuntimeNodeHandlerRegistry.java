/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.ir.NodeType;

import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Set;

final class RuntimeNodeHandlerRegistry {
    private final EnumMap<NodeType, RuntimeNodeHandler> handlers;

    RuntimeNodeHandlerRegistry(Collection<? extends RuntimeNodeHandler> handlers) {
        if (handlers == null) {
            throw new IllegalArgumentException("Runtime node handlers are required");
        }
        EnumMap<NodeType, RuntimeNodeHandler> indexed = new EnumMap<>(NodeType.class);
        for (RuntimeNodeHandler handler : handlers) {
            if (handler == null) {
                throw new IllegalArgumentException("Runtime node handler is required");
            }
            Set<NodeType> types = handler.types();
            if (types == null || types.isEmpty()) {
                throw new IllegalArgumentException("Runtime node handler types are required");
            }
            for (NodeType type : types) {
                if (type == null) {
                    throw new IllegalArgumentException("Runtime node handler type is required");
                }
                if (indexed.putIfAbsent(type, handler) != null) {
                    throw new IllegalArgumentException("Duplicate runtime node handler: " + type);
                }
            }
        }
        EnumSet<NodeType> missing = EnumSet.allOf(NodeType.class);
        missing.removeAll(indexed.keySet());
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Missing runtime node handlers: " + missing);
        }
        this.handlers = new EnumMap<>(indexed);
    }

    RuntimeNodeHandler handler(NodeType type) {
        if (type == null) {
            throw new IllegalArgumentException("Node type is required");
        }
        return handlers.get(type);
    }

    int size() {
        return handlers.size();
    }
}
