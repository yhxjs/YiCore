/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.web;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RTest {
    @Test
    void ok_withData() {
        R<Integer> r = R.ok(42);
        assertEquals(200, r.getCode());
        assertEquals(42, r.getData());
        assertTrue(R.isSuccess(r));
    }

    @Test
    void ok_withStringData_viaMsgAndData() {
        R<String> r = R.ok("操作成功", "x");
        assertEquals(200, r.getCode());
        assertEquals("x", r.getData());
        assertTrue(R.isSuccess(r));
    }

    @Test
    void fail_withCode() {
        R<Void> r = R.fail(401, "unauthorized");
        assertEquals(401, r.getCode());
        assertEquals("unauthorized", r.getMsg());
        assertTrue(R.isError(r));
    }
}
