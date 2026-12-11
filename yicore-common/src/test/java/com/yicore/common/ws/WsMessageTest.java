/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.ws;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WsMessageTest {

    @Test
    void of_setsTypeAndData() {
        Map<String, Object> payload = Map.of("userId", 1L, "status", "LOCK");
        WsMessage msg = WsMessage.of("COLLAB_LOCK", payload);
        assertEquals("COLLAB_LOCK", msg.getType());
        assertEquals(payload, msg.getData());
    }

    @Test
    void of_allowsNullData() {
        WsMessage msg = WsMessage.of("PING", null);
        assertEquals("PING", msg.getType());
        assertNull(msg.getData());
    }

    @Test
    void setters_work() {
        WsMessage msg = new WsMessage();
        msg.setType("X");
        msg.setData("y");
        assertEquals("X", msg.getType());
        assertEquals("y", msg.getData());
    }
}
