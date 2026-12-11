/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.component.*;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public final class LoopGuardComponent implements RuntimeComponent {
    @Override public String code() { return "flowLoopGuard"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() { return new ComponentContract(Set.of("loop"), Set.of(), Map.of("required", List.of("maxIterations"))); }
    @Override public ComponentResult execute(ComponentRequest request) {
        int max = ((Number) request.config().get("maxIterations")).intValue();
        if (max < 1 || max > 1000 || ((Number) request.input().get("loop.index")).intValue() >= max) throw new IllegalArgumentException("循环超过执行上限");
        return VoidResult.INSTANCE;
    }
}
