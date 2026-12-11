/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.normalize;

import com.yicore.runtime.value.PlainJsonValues;

import java.util.Map;
import java.util.Objects;

public record ActionTriggerConfig(
        String subjectCode,
        String actionCode,
        Map<String, Object> params,
        boolean failOnError,
        boolean voidReturn,
        com.yicore.engine.gateway.GatewayService.RouteStrategy routeStrategy,
        String actionContractHash
) implements ComponentConfig {
    public ActionTriggerConfig {
        subjectCode = Objects.requireNonNull(subjectCode, "subjectCode");
        actionCode = Objects.requireNonNull(actionCode, "actionCode");
        params = PlainJsonValues.immutableMapCopy(params);
        routeStrategy = Objects.requireNonNull(routeStrategy, "routeStrategy");
        if (actionContractHash == null || !actionContractHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("动作契约标识缺失或无效，请重新校验并发布");
    }
}
