/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ResourceAccessServiceTest {
    @Test
    void implementationStepsWithoutFlowOrVersionCannotPassVisibilityChecks() {
        var jdbc = mock(JdbcTemplate.class);
        var access = new ResourceAccessService(jdbc, org.mockito.Mockito.mock(com.yicore.engine.security.TenantExecutionLeases.class));

        assertFalse(access.allowsImplementationStep(null, "1"));
        assertFalse(access.allowsImplementationStep(" ", "1"));
        assertFalse(access.allowsImplementationStep("root", null));
        assertFalse(access.allowsImplementationStep("root", " "));
        verifyNoInteractions(jdbc);
    }
}
