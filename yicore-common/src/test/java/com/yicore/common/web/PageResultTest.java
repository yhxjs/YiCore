/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.web;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PageResultTest {
    @Test
    void of_computesPages() {
        PageResult<String> p = PageResult.of(java.util.List.of("a"), 25L, 1, 10);
        assertEquals(3, p.getPages());
    }
}
