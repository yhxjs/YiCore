/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.action;

import com.yicore.engine.runtime.error.ActionExecutionFailure;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ExecutionResources;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.context.ReadOnlyContext;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.trace.NodeDataCapture;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActionTriggerRuntimeComponentTest {

    @Test
    void nonVoidActionReturnsValueResultWithoutWritingVars() {
        ActionTriggerProcessor processor = mock(ActionTriggerProcessor.class);
        when(processor.execute(any(), any())).thenReturn(Map.of("id", 1));
        ActionTriggerRuntimeComponent component = component(processor);
        MutableContext vars = mock(MutableContext.class);

        ValueResult result = assertInstanceOf(ValueResult.class,
                component.execute(request(false, vars)));

        assertEquals(Map.of("id", 1), result.value());
        assertEquals("actionTrigger", component.code());
        assertEquals(ComponentKind.ACTION, component.kind());
        assertEquals(Set.of("input", "vars"), component.contract().readPaths());
        assertEquals(Set.of(), component.contract().writePaths());
        verify(vars, never()).set(any(), any());
    }

    @Test
    void voidActionReturnsVoidResult() {
        ActionTriggerProcessor processor = mock(ActionTriggerProcessor.class);
        when(processor.execute(any(), any())).thenReturn(null);

        Object result = component(processor).execute(request(true, mock(MutableContext.class)));

        assertSame(VoidResult.INSTANCE, result);
    }

    @Test
    void actionFailureMapsToStableTrustedNonRetryableCode() {
        ActionTriggerProcessor processor = mock(ActionTriggerProcessor.class);
        ActionExecutionFailure source = new ActionExecutionFailure(
                new IllegalStateException("business-secret"));
        when(processor.execute(any(), any())).thenThrow(source);

        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> component(processor).execute(request(false, mock(MutableContext.class))));

        assertEquals(ErrorCodes.COMPONENT_ACTION_FAILED, failure.code());
        assertEquals("Action execution failed", failure.error().message());
        assertEquals(false, failure.error().retryable());
        assertSame(source, failure.getCause());
    }

    @Test
    void ordinaryProcessingFailureCannotUseTrustedActionCode() {
        ActionTriggerProcessor processor = mock(ActionTriggerProcessor.class);
        when(processor.execute(any(), any())).thenThrow(new ComponentProcessingFailure(
                ComponentFailureKind.CONFIGURATION, false, new IllegalArgumentException("secret")));

        RuntimeFailure failure = assertThrows(RuntimeFailure.class,
                () -> component(processor).execute(request(false, mock(MutableContext.class))));

        assertEquals(ErrorCodes.COMPONENT_FAILED, failure.code());
    }

    @Test
    void runtimeControlFailurePropagatesWithoutActionMapping() {
        ActionTriggerProcessor processor = mock(ActionTriggerProcessor.class);
        RuntimeFailure expected = new RuntimeFailure(ErrorCodes.RUNTIME_CANCELLED, "cancelled");
        when(processor.execute(any(), any())).thenThrow(expected);

        RuntimeFailure actual = assertThrows(RuntimeFailure.class,
                () -> component(processor).execute(request(false, mock(MutableContext.class))));

        assertSame(expected, actual);
        assertEquals(ErrorCodes.RUNTIME_CANCELLED, actual.code());
    }

    private static ActionTriggerRuntimeComponent component(ActionTriggerProcessor processor) {
        return new ActionTriggerRuntimeComponent(
                processor, new NormalizedComponentConfigCodec(), new RuntimeComponentFailureMapper());
    }

    private static ComponentRequest request(boolean voidReturn, MutableContext vars) {
        return new ComponentRequest(
                "node", emptyContext(), vars,
                Map.of(
                        "subjectCode", "subject",
                        "actionCode", "run",
                        "params", Map.of(),
                        "failOnError", true,
                        "routeStrategy", "ROUND_ROBIN",
                        "actionContractHash", "a".repeat(64),
                        "voidReturn", voidReturn
                ),
                new CancellationSource().token(),
                Deadline.unlimited(Clock.systemUTC()),
                "execution", 1
        , new ExecutionResources(), NodeDataCapture.disabled());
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
