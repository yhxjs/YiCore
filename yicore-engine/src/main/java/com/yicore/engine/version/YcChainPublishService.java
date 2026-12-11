/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

/** Publishes a validated business-flow snapshot by exact version and hash. */
public interface YcChainPublishService {
    void publish(Long chainId, Integer version, String compiledHash);
}
