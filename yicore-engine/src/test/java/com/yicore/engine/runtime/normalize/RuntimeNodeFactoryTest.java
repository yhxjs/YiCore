/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ResiliencePolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class RuntimeNodeFactoryTest {

    private final RuntimeNodeFactory factory = new RuntimeNodeFactory();

    @Test
    void ordinaryExecutionRootIsTheSingleComponentNode() {
        NormalizedComponentNode normalized = new NormalizedComponentNode(
                "node", "varAssign", new VarAssignConfig("value"),
                Map.of("targetVar", "x", "value", "value"),
                new ResiliencePolicy(100, 1, 2), Map.of("value", "vars.x"), false);

        NodeDefinition component = factory.component(normalized, null);
        NodeDefinition root = factory.executionRoot(normalized, component);

        assertSame(component, root);
        assertEquals(NodeType.COMPONENT, root.type());
        assertEquals("varAssign", root.component());
        assertEquals(Map.of("value", "vars.x"), root.outputMap());
        assertEquals(new ResiliencePolicy(100, 1, 2), root.resilience());
    }

    @Test
    void outputOverrideReplacesRatherThanMergesFormalMapping() {
        NormalizedComponentNode normalized = action(false);

        NodeDefinition component = factory.component(normalized, Map.of("value", "output.result"));

        assertEquals(Map.of("value", "output.result"), component.outputMap());
    }

    @Test
    void skippedActionFailureUsesExactTryCatchWithEmptyThenBody() {
        NormalizedComponentNode normalized = action(true);
        NodeDefinition component = factory.component(normalized, null);

        NodeDefinition root = factory.executionRoot(normalized, component);

        assertEquals(NodeType.TRY, root.type());
        assertSame(component, root.body());
        assertEquals(List.of(ErrorCodes.COMPONENT_ACTION_FAILED), root.catchMatch());
        assertEquals("actionFailure", root.catchAs());
        assertEquals(NodeType.THEN, root.catchBody().type());
        assertEquals(List.of(), root.catchBody().children());
    }

    private static NormalizedComponentNode action(boolean skip) {
        return new NormalizedComponentNode(
                "node", "actionTrigger",
                new ActionTriggerConfig("subject", "action", Map.of(), !skip, false, com.yicore.engine.gateway.GatewayService.RouteStrategy.ROUND_ROBIN, "a".repeat(64)),
                Map.of("subjectCode", "subject", "actionCode", "action", "failOnError", !skip),
                new ResiliencePolicy(0, 0, 0), Map.of("value", "vars.result"), skip);
    }
}
