/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.contract.FieldSchema;
import java.util.Map;

/** Uses the executed immutable schema when persisting diagnostic values. */
public final class FlowDiagnosticSchema {
    private FlowDiagnosticSchema() { }
    public static Object redact(CompiledChain chain, Object value, boolean input) {
        if (chain.root() == null) return value;
        for (var node : chain.root().children()) {
            boolean match = input ? "fieldMap".equals(node.componentCode()) && "input".equals(node.config().get("source"))
                    : "flowOutput".equals(node.componentCode());
            if (match && node.config().get("schema") instanceof Map<?, ?> schema) {
                @SuppressWarnings("unchecked") var definition = (Map<String, Object>) schema;
                return new FieldSchema(definition).redact(value);
            }
        }
        return value;
    }
}
