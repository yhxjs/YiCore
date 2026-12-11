/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public final class RuntimeNodeFactory {

    public NodeDefinition component(
            NormalizedComponentNode normalized,
            Map<String, String> outputOverride
    ) {
        Map<String, String> outputMap = outputOverride == null
                ? normalized.outputMap() : Map.copyOf(outputOverride);
        return node(
                normalized.nodeId(), NodeType.COMPONENT, null, List.of(), null,
                null, List.of(), normalized.componentCode(), normalized.canonicalConfig(),
                normalized.resilience(), outputMap
        );
    }

    public NodeDefinition executionRoot(
            NormalizedComponentNode normalized,
            NodeDefinition componentNode
    ) {
        if (!normalized.skipActionFailure()) {
            return componentNode;
        }
        NodeDefinition emptyCatch = node(
                normalized.nodeId() + "__action_skip", NodeType.THEN, null, List.of(), null,
                null, List.of(), null, Map.of(), null, Map.of()
        );
        return node(
                normalized.nodeId() + "__action_try", NodeType.TRY, componentNode, List.of(), emptyCatch,
                null, List.of(ErrorCodes.COMPONENT_ACTION_FAILED), null, Map.of(), null, Map.of()
        );
    }

    private static NodeDefinition node(
            String id,
            NodeType type,
            NodeDefinition body,
            List<NodeDefinition> children,
            NodeDefinition catchBody,
            NodeDefinition finallyBody,
            List<String> catchMatch,
            String component,
            Map<String, Object> config,
            com.yicore.runtime.ir.ResiliencePolicy resilience,
            Map<String, String> outputMap
    ) {
        return new NodeDefinition(
                id, type, null, children, body, null, null, null, Map.of(), null,
                catchBody, finallyBody, catchMatch, catchMatch.isEmpty() ? null : "actionFailure",
                component, config, resilience,
                null, null, null, null, null, null,
                Map.of(), outputMap, null, null, null, null, Map.of(), null
        );
    }
}
