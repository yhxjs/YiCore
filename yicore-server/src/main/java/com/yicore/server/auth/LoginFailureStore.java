/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

interface LoginFailureStore {
    long failures(String key);

    long increment(String key);

    void remove(String key);

    long generation(String key);

    long advanceGeneration(String key);
}
