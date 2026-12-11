/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.security;

/** Reloads an authenticated identity from the authoritative authorization store. */
public interface CurrentIdentityValidator {
    void validate(LoginUser user);
}
