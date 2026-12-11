/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.variable;

import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ExecutionResources;
import com.yicore.runtime.component.ValueResult;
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

class VarAssignRuntimeComponentTest {

    @Test
    void descriptorAndExecutionUseValueResultWithoutWritingVars() {
        VarAssignProcessor processor = mock(VarAssignProcessor.class);
        when(processor.execute(any(), any())).thenReturn(7);
        VarAssignRuntimeComponent component = new VarAssignRuntimeComponent(
                processor, new NormalizedComponentConfigCodec(), new RuntimeComponentFailureMapper());
        MutableContext vars = mock(MutableContext.class);

        ValueResult result = assertInstanceOf(ValueResult.class, component.execute(new ComponentRequest(
                "node", emptyContext(), vars, Map.of("targetVar", "x", "value", 7),
                new CancellationSource().token(), Deadline.unlimited(Clock.systemUTC()), "exec", 1, new ExecutionResources(), NodeDataCapture.disabled())));

        assertEquals("varAssign", component.code());
        assertEquals(ComponentKind.ACTION, component.kind());
        assertEquals(Set.of("input", "vars"), component.contract().readPaths());
        assertEquals(Set.of(), component.contract().writePaths());
        assertEquals(7, result.value());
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
