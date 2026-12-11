/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SecurityContextTest {

    @AfterEach
    void tearDown() {
        SecurityContext.clear();
    }

    @Test
    void set_get_clear() {
        LoginUser u = new LoginUser();
        u.setUserId(1L);
        u.setUserName("alice");
        u.setNickName("爱丽丝");
        SecurityContext.set(u);
        assertEquals("alice", SecurityContext.currentUsername());
        assertEquals(1L, SecurityContext.currentUserId());
        assertEquals("爱丽丝", SecurityContext.currentNickName());
        assertSame(u, SecurityContext.get());
        SecurityContext.clear();
        assertNull(SecurityContext.get());
        assertNull(SecurityContext.currentUserId());
        assertNull(SecurityContext.currentUsername());
        assertNull(SecurityContext.currentNickName());
    }

    @Test
    void currentUsernameOrSystem_returnsSystemWhenAbsent() {
        assertEquals("system", SecurityContext.currentUsernameOrSystem());

        LoginUser blank = new LoginUser();
        blank.setUserName("  ");
        SecurityContext.set(blank);
        assertEquals("system", SecurityContext.currentUsernameOrSystem());

        LoginUser named = new LoginUser();
        named.setUserName("bob");
        SecurityContext.set(named);
        assertEquals("bob", SecurityContext.currentUsernameOrSystem());
    }
}
