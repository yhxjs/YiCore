/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.component.*;
import org.springframework.stereotype.Component;
import java.util.Map;
import java.util.Set;

/** Writes only validated public fields; the runtime commits the staged context atomically. */
@Component
public final class FlowOutputComponent implements RuntimeComponent {
    private final FieldBindingComponent bindings;
    public FlowOutputComponent(FieldBindingComponent bindings) { this.bindings = bindings; }
    @Override public String code() { return "flowOutput"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() { return new ComponentContract(Set.of("input", "vars"), Set.of("output"), Map.of()); }
    @Override public ComponentResult execute(ComponentRequest request) {
        Object output = ((ValueResult) bindings.execute(request)).value();
        if (!(output instanceof Map<?, ?> fields) || fields.keySet().stream().anyMatch(k -> !(k instanceof String s) || s.contains("."))) {
            throw new IllegalArgumentException("Flow output must have addressable object fields");
        }
        fields.forEach((name, value) -> request.vars().set("output." + name, value));
        return VoidResult.INSTANCE;
    }
}
