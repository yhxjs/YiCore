/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.yicore.engine.domain.vo.YcComponentVO;
import com.yicore.engine.service.YcComponentQueryService;
import com.yicore.runtime.component.ComponentDescriptor;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.MutableComponentRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class YcComponentQueryServiceImpl implements YcComponentQueryService {

    private static final String SOURCE_JAVA = "java";
    private static final int ENABLE_ON = 1;
    private static final String TYPE_COMMON = "common";
    private static final String TYPE_BOOLEAN = "boolean";
    private static final String TYPE_SWITCH = "switch";
    private static final String TYPE_ITERATOR = "iterator";

    private static final Map<String, String> BUILT_IN_NAMES = Map.of(
            "varAssign", "变量赋值",
            "conditionJudge", "条件判断",
            "actionTrigger", "触发动作"
    );

    private final MutableComponentRegistry componentRegistry;

    @Override
    public List<YcComponentVO> list() {
        return componentRegistry.descriptors().stream()
                .map(YcComponentQueryServiceImpl::javaComponent)
                .sorted(Comparator.comparing(YcComponentVO::getNodeId))
                .toList();
    }

    private static YcComponentVO javaComponent(ComponentDescriptor descriptor) {
        YcComponentVO component = new YcComponentVO();
        component.setNodeId(descriptor.code());
        component.setNodeName(BUILT_IN_NAMES.getOrDefault(descriptor.code(), descriptor.code()));
        component.setSource(SOURCE_JAVA);
        component.setType(javaType(descriptor.kind()));
        component.setEnable(ENABLE_ON);
        component.setConfigSchema(descriptor.contract().configSchema());
        component.setAuthoring(!com.yicore.engine.flow.AtomicCapabilities.INTERNAL.contains(descriptor.code()));
        return component;
    }

    private static String javaType(ComponentKind kind) {
        return switch (kind) {
            case ACTION -> TYPE_COMMON;
            case CONDITION -> TYPE_BOOLEAN;
            case SWITCH -> TYPE_SWITCH;
            case ITERATOR_SOURCE -> TYPE_ITERATOR;
        };
    }

}
