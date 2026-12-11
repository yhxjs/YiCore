/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LikeKeywordEscapeUtilTest {

    @Test
    void escapesWildcardsWithBackslashFirst() {
        assertEquals("a\\%b", LikeKeywordEscapeUtil.escape("a%b"));
        assertEquals("a\\_b", LikeKeywordEscapeUtil.escape("a_b"));
        assertEquals("a\\\\b", LikeKeywordEscapeUtil.escape("a\\b"));
        // 反斜杠必须先转义，否则 %/_ 的转义符本身会被二次转义
        assertEquals("\\\\\\%\\_", LikeKeywordEscapeUtil.escape("\\%_"));
    }

    @Test
    void keepsPlainKeywordUnchanged() {
        assertEquals("risk", LikeKeywordEscapeUtil.escape("risk"));
        assertEquals("订单链-2026 v1", LikeKeywordEscapeUtil.escape("订单链-2026 v1"));
    }

    @Test
    void nullInputStaysNull() {
        assertNull(LikeKeywordEscapeUtil.escape(null));
    }

    @Test
    void emptyInputStaysEmpty() {
        assertEquals("", LikeKeywordEscapeUtil.escape(""));
    }
}
