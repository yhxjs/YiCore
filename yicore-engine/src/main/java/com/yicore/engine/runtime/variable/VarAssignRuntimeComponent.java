/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.variable;

import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.engine.runtime.normalize.VarAssignConfig;
import com.yicore.engine.runtime.support.RuntimeExecutionControl;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.error.RuntimeFailure;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
public final class VarAssignRuntimeComponent implements RuntimeComponent {
    private static final ComponentContract CONTRACT = new ComponentContract(
            Set.of("input", "vars"),
            Set.of(),
            Map.of(
                    "required", List.of("targetVar"),
                    "properties", Map.of("targetVar", "variable-id", "value", "plain-json")
            )
    );

    private final VarAssignProcessor processor;
    private final NormalizedComponentConfigCodec codec;
    private final RuntimeComponentFailureMapper failureMapper;

    public VarAssignRuntimeComponent(
            VarAssignProcessor processor,
            NormalizedComponentConfigCodec codec,
            RuntimeComponentFailureMapper failureMapper
    ) {
        this.processor = Objects.requireNonNull(processor, "processor");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.failureMapper = Objects.requireNonNull(failureMapper, "failureMapper");
    }

    @Override
    public String code() {
        return "varAssign";
    }

    @Override
    public ComponentKind kind() {
        return ComponentKind.ACTION;
    }

    @Override
    public ComponentContract contract() {
        return CONTRACT;
    }

    @Override
    public ComponentResult execute(ComponentRequest request) {
        try {
            VarAssignConfig config = (VarAssignConfig) codec.decode(code(), request.config());
            Object value = processor.execute(
                    config,
                    new RuntimeExecutionControl(request.nodeId(), request.cancellation(), request.deadline())
            );
            return new ValueResult(value);
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (ComponentProcessingFailure failure) {
            throw failureMapper.map(request.nodeId(), code(), failure);
        } catch (RuntimeException failure) {
            throw failureMapper.map(request.nodeId(), code(), new ComponentProcessingFailure(
                    ComponentFailureKind.CONFIGURATION, false, failure));
        }
    }
}
