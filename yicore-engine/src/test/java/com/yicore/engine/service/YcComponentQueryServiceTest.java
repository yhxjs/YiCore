/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.vo.YcComponentVO;
import com.yicore.engine.service.impl.YcComponentQueryServiceImpl;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.VoidResult;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class YcComponentQueryServiceTest {

    private static final ComponentContract CONTRACT =
            new ComponentContract(Set.of(), Set.of(), Map.of());

    @Test
    void returnsOnlyRuntimeRegistryDescriptors() {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        registry.register(component("varAssign", ComponentKind.ACTION));
        registry.register(component("customSwitch", ComponentKind.SWITCH));

        YcComponentQueryServiceImpl service = new YcComponentQueryServiceImpl(registry);

        assertThat(service.list())
                .extracting(
                        YcComponentVO::getNodeId,
                        YcComponentVO::getNodeName,
                        YcComponentVO::getType,
                        YcComponentVO::getSource,
                        YcComponentVO::getEnable)
                .containsExactly(
                        tuple("customSwitch", "customSwitch", "switch", "java", 1),
                        tuple("varAssign", "变量赋值", "common", "java", 1));
    }

    private static RuntimeComponent component(String code, ComponentKind kind) {
        return new RuntimeComponent() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public ComponentKind kind() {
                return kind;
            }

            @Override
            public ComponentContract contract() {
                return CONTRACT;
            }

            @Override
            public ComponentResult execute(ComponentRequest request) {
                return VoidResult.INSTANCE;
            }
        };
    }
}
