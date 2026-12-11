/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.error;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class RuntimeComponentFailureMapperTest {

    private final RuntimeComponentFailureMapper mapper = new RuntimeComponentFailureMapper();

    @Test
    void actionFailureUsesDedicatedNonRetryableSafeError() {
        ActionExecutionFailure source = new ActionExecutionFailure(new IllegalStateException("secret"));

        RuntimeFailure mapped = mapper.map("node-1", "actionTrigger", source);

        assertSafe(mapped, ErrorCodes.COMPONENT_ACTION_FAILED, "Action execution failed", false);
        assertSame(source, mapped.getCause());
    }

    @Test
    void retryableProcessingFailureUsesOrdinarySafeError() {
        ComponentProcessingFailure source = new ComponentProcessingFailure(
                ComponentFailureKind.TRANSPORT, true, new IllegalStateException("jdbc:secret"));

        RuntimeFailure mapped = mapper.map("node-1", "dataOperation", source);

        assertSafe(mapped, ErrorCodes.COMPONENT_FAILED, "Component execution failed", true);
        assertSame(source, mapped.getCause());
    }

    @Test
    void nonRetryableProcessingFailureUsesOrdinarySafeError() {
        ComponentProcessingFailure source = new ComponentProcessingFailure(
                ComponentFailureKind.CONFIGURATION, false, new IllegalArgumentException("secret"));

        RuntimeFailure mapped = mapper.map("node-1", "httpRequest", source);

        assertSafe(mapped, ErrorCodes.COMPONENT_FAILED, "Component execution failed", false);
        assertSame(source, mapped.getCause());
    }

    private static void assertSafe(
            RuntimeFailure mapped,
            String code,
            String message,
            boolean retryable
    ) {
        assertEquals(code, mapped.code());
        assertEquals(message, mapped.error().message());
        assertEquals("node-1", mapped.error().nodeId());
        assertEquals(code.equals(ErrorCodes.COMPONENT_ACTION_FAILED) ? "actionTrigger"
                : retryable ? "dataOperation" : "httpRequest", mapped.error().componentCode());
        assertEquals(ErrorCategory.COMPONENT, mapped.error().category());
        assertEquals(retryable, mapped.error().retryable());
        assertEquals(Map.of(), mapped.error().details());
        assertEquals(List.of(), mapped.error().suppressedErrors());
    }
}
