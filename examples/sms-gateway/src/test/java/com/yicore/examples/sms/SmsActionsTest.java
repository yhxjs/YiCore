/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.examples.sms;

import com.yicore.gateway.GatewayClient;
import org.junit.jupiter.api.Test;
import java.util.Base64;
import java.util.Set;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class SmsActionsTest {
    @Test void sendsSimulatedReceiptsAndQueriesThemByMessageId() {
        var actions = new SmsActions("sms-1");
        var receipt = actions.send("13800000000", "LOGIN", "测试验证码");
        assertEquals("SIMULATED", receipt.get("status"));
        assertEquals(true, receipt.get("demo"));
        assertEquals("sms-1", receipt.get("instance"));
        assertEquals("13800000000", receipt.get("phone"));
        assertEquals(receipt, actions.status((String) receipt.get("msgId")));
        assertNotEquals(receipt.get("msgId"), actions.send("13800000000", null, null).get("msgId"));
        assertEquals("NOT_FOUND", actions.status("unknown").get("status"));
        assertEquals("NOT_FOUND", new SmsActions("sms-2").status((String) receipt.get("msgId")).get("status"));
    }

    @Test void rejectsInvalidInputsAndRetainsOnlyRecentReceipts() {
        var actions = new SmsActions("sms-1");
        assertThrows(IllegalArgumentException.class, () -> actions.send("", null, null));
        assertThrows(IllegalArgumentException.class, () -> actions.send("13800000000", "UNKNOWN", null));
        assertThrows(IllegalArgumentException.class, () -> actions.status(" "));
        var oldest = actions.send("13800000000", null, null);
        for (int i = 0; i < 1000; i++) actions.send("13800000000", null, null);
        assertEquals("NOT_FOUND", actions.status((String) oldest.get("msgId")).get("status"));
    }

    @Test void sdkDiscoversSmsActionsWithTheirInputContracts() {
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        try (var client = new GatewayClient(new GatewayClient.Config("http://localhost:8714", "demo_sms", "sms-1",
                "http://localhost:9091/yicore/rpc", "127.0.0.1", 9091, "gw_sms_test", secret, GatewayClient.Config.DEFAULT_NONCE_CAPACITY), new SmsActions("sms-1"))) {
            assertEquals(Set.of("send", "status"), client.actions().stream().map(a -> a.code()).collect(Collectors.toSet()));
            var send = client.actions().stream().filter(a -> a.code().equals("send")).findFirst().orElseThrow();
            assertEquals("phone", send.params().getFirst().name());
            assertTrue(send.params().getFirst().required());
            assertEquals(Set.of("LOGIN", "ORDER"), Set.copyOf(send.params().get(1).enumOptions()));
            assertEquals("content", send.params().get(2).name());
        }
    }
}
