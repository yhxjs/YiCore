/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;

import java.util.Collection;

public interface ChainRegistry {
    CompiledChain get(String chainCode, String version);

    CompiledChain getPublished(String chainCode);

    void publish(CompiledChain chain);

    void unload(String chainCode);

    void replaceAllPublished(Collection<CompiledChain> published);
}
