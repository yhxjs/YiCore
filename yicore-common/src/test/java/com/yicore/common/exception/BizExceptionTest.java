/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.exception;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BizExceptionTest {

    @Test
    void messageOnly_defaultsCode500() {
        BizException ex = new BizException("bad");
        assertEquals(500, ex.getCode());
        assertEquals("bad", ex.getMessage());
    }

    @Test
    void codeAndMessage() {
        BizException ex = new BizException(401, "unauthorized");
        assertEquals(401, ex.getCode());
        assertEquals("unauthorized", ex.getMessage());
        assertTrue(ex instanceof RuntimeException);
    }
}
