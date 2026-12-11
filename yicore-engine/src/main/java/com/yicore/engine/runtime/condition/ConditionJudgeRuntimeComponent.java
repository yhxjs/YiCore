/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.condition;

import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.engine.runtime.normalize.ConditionJudgeConfig;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.engine.runtime.support.RuntimeExecutionControl;
import com.yicore.runtime.component.BooleanResult;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.context.ReadOnlyContext;
import com.yicore.runtime.error.RuntimeFailure;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
public final class ConditionJudgeRuntimeComponent implements RuntimeComponent {
    private static final ComponentContract CONTRACT = new ComponentContract(
            Set.of("input", "vars"),
            Set.of(),
            Map.of(
                    "required", List.of("expression"),
                    "properties", Map.of("expression", "condition-expression")
            )
    );

    private final ConditionJudgeProcessor processor;
    private final NormalizedComponentConfigCodec codec;
    private final RuntimeComponentFailureMapper failureMapper;

    public ConditionJudgeRuntimeComponent(
            ConditionJudgeProcessor processor,
            NormalizedComponentConfigCodec codec,
            RuntimeComponentFailureMapper failureMapper
    ) {
        this.processor = Objects.requireNonNull(processor, "processor");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.failureMapper = Objects.requireNonNull(failureMapper, "failureMapper");
    }

    @Override
    public String code() {
        return "conditionJudge";
    }

    @Override
    public ComponentKind kind() {
        return ComponentKind.CONDITION;
    }

    @Override
    public ComponentContract contract() {
        return CONTRACT;
    }

    @Override
    public ComponentResult execute(ComponentRequest request) {
        RuntimeExecutionControl control = new RuntimeExecutionControl(
                request.nodeId(), request.cancellation(), request.deadline());
        try {
            ConditionJudgeConfig config = (ConditionJudgeConfig) codec.decode(code(), request.config());
            control.checkpoint();
            boolean value = processor.execute(config, new RuntimeConditionContext(request.input(), request.vars()));
            control.checkpoint();
            return new BooleanResult(value);
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (ComponentProcessingFailure failure) {
            throw failureMapper.map(request.nodeId(), code(), failure);
        } catch (RuntimeException failure) {
            throw failureMapper.map(request.nodeId(), code(), new ComponentProcessingFailure(
                    ComponentFailureKind.CONFIGURATION, false, failure));
        }
    }

    private record RuntimeConditionContext(
            ReadOnlyContext input,
            MutableContext vars
    ) implements ReadOnlyContext {
        private RuntimeConditionContext {
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(vars, "vars");
        }

        @Override
        public Object get(String path) {
            if (path.startsWith("vars.")) {
                return vars.get(path);
            }
            if (path.startsWith("input.")) {
                return input.get(path);
            }
            return null;
        }

        @Override
        public <T> T get(String path, Class<T> type) {
            Object value = get(path);
            return value == null ? null : type.cast(value);
        }

        @Override
        public boolean contains(String path) {
            if (path.startsWith("vars.")) {
                return vars.contains(path);
            }
            return path.startsWith("input.") && input.contains(path);
        }
    }
}
