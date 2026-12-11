/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import org.mockito.Answers;
import org.mockito.Mockito;

/** 非授权单元测试显式使用的资源端口替身；授权集成测试使用真实服务。 */
public final class ResourceAccessTestSupport {
    private ResourceAccessTestSupport() { }

    public static ResourceAccessService allowAll() {
        return Mockito.mock(ResourceAccessService.class, invocation -> switch (invocation.getMethod().getName()) {
            case "queryScope", "optionalQueryScope" -> new ResourceAccessService.QueryScope(
                    1L, true, "FLOW", invocation.getArgument(1), 1L, false);
            case "tenantId", "tenantByCode" -> 1L;
            case "allows", "allowsCurrent", "allowsByCode" -> true;
            default -> Answers.RETURNS_DEFAULTS.answer(invocation);
        });
    }
}
