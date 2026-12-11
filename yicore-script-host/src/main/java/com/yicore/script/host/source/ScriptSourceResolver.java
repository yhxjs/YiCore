/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.source;

import java.util.Optional;

@FunctionalInterface
public interface ScriptSourceResolver {
    Optional<ResolvedScript> find(String scriptCode, String version);
}
