/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.condition;

import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ExecutionResources;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.context.ReadOnlyContext;
import com.yicore.runtime.trace.NodeDataCapture;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConditionJudgeRuntimeComponentTest {

    @Test
    void realRuntimeContextResolvesNamespacedInputsAndLocalVariables() {
        var context = new com.yicore.runtime.context.DefaultExecutionContext(Map.of("age", 21), Map.of("age", 18), Map.of());
        var codec = new NormalizedComponentConfigCodec();
        var component = new ConditionJudgeRuntimeComponent(new ConditionJudgeProcessor(new com.yicore.runtime.condition.ConditionEvaluator()),
                codec, new RuntimeComponentFailureMapper());
        for (String namespace : java.util.List.of("input", "vars")) {
            var expression = com.yicore.runtime.condition.ConditionExpression.rule(new com.yicore.runtime.condition.ConditionRule(
                    "$." + namespace + ".age", com.yicore.runtime.condition.ComparisonOperator.EQ, namespace.equals("input") ? 21 : 18, null));
            var result = (BooleanResult) component.execute(new ComponentRequest("node", context, context,
                    Map.of("expression", codec.expressionToPlain(expression)), new CancellationSource().token(), Deadline.unlimited(Clock.systemUTC()), "exec", 1, new ExecutionResources(), NodeDataCapture.disabled()));
            assertEquals(true, result.value());
        }
    }

    @Test
    void missingLocalVariableDoesNotReadSameNamedInput() {
        var context = new com.yicore.runtime.context.DefaultExecutionContext(Map.of("age", 21), Map.of(), Map.of());
        var component = new ConditionJudgeRuntimeComponent(new ConditionJudgeProcessor(new com.yicore.runtime.condition.ConditionEvaluator()),
                new NormalizedComponentConfigCodec(), new RuntimeComponentFailureMapper());
        var result = (BooleanResult) component.execute(new ComponentRequest("node", context, context,
                Map.of("expression", Map.of("logic", "RULE", "leftPath", "$.vars.age", "operator", "IS_NULL")),
                new CancellationSource().token(), Deadline.unlimited(Clock.systemUTC()), "exec", 1, new ExecutionResources(), NodeDataCapture.disabled()));
        assertEquals(true, result.value());
    }

    @Test
    void returnsBooleanResultWithConditionContractAndNeverWritesVars() {
        ConditionJudgeProcessor processor = mock(ConditionJudgeProcessor.class);
        when(processor.execute(any(), any())).thenReturn(true);
        NormalizedComponentConfigCodec codec = new NormalizedComponentConfigCodec();
        ConditionJudgeRuntimeComponent component = new ConditionJudgeRuntimeComponent(
                processor, codec, new RuntimeComponentFailureMapper());
        MutableContext vars = mock(MutableContext.class);
        Map<String, Object> expression = codec.expressionToPlain(
                com.yicore.runtime.condition.ConditionExpression.rule(
                        new com.yicore.runtime.condition.ConditionRule(
                                "$.vars.x",
                                com.yicore.runtime.condition.ComparisonOperator.EQ,
                                1,
                                null
                        )
                ));

        BooleanResult result = assertInstanceOf(BooleanResult.class, component.execute(new ComponentRequest(
                "node", emptyContext(), vars, Map.of("expression", expression),
                new CancellationSource().token(), Deadline.unlimited(Clock.systemUTC()), "exec", 1, new ExecutionResources(), NodeDataCapture.disabled())));

        assertEquals(true, result.value());
        assertEquals("conditionJudge", component.code());
        assertEquals(ComponentKind.CONDITION, component.kind());
        assertEquals(Set.of("input", "vars"), component.contract().readPaths());
        assertEquals(Set.of(), component.contract().writePaths());
        verify(vars, never()).set(any(), any());
    }

    private static ReadOnlyContext emptyContext() {
        return new ReadOnlyContext() {
            @Override
            public Object get(String path) {
                return null;
            }

            @Override
            public <T> T get(String path, Class<T> type) {
                return null;
            }

            @Override
            public boolean contains(String path) {
                return false;
            }
        };
    }
}
