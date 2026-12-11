/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.runtime.compile.ChainDefinitionResolver;
import com.yicore.runtime.ir.IrDocument;

import java.util.Objects;

/** Resolves only exact immutable database versions; latest is never accepted. */
public final class DatabaseChainDefinitionResolver implements ChainDefinitionResolver {
    private final com.yicore.engine.component.ComponentArtifactRepository components;

    public DatabaseChainDefinitionResolver(com.yicore.engine.component.ComponentArtifactRepository components) {
        this.components = Objects.requireNonNull(components, "components");
    }

    @Override
    public com.yicore.runtime.compile.ComponentDefinition resolveComponent(String code, String version) {
        return components.resolve(code, version);
    }
}
