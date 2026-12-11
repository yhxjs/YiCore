/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;


@FunctionalInterface
public interface ChainDefinitionResolver {
    ComponentDefinition resolveComponent(String componentCode, String version);
}
