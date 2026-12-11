/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;

/** Pins one registry generation for the duration of an execution. */
public interface RuntimeRegistryLease extends AutoCloseable {
    long generation();

    CompiledChain chain();

    RegistryIdentity identity();

    @Override
    void close();
}
