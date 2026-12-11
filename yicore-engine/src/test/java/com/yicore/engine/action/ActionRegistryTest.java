/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.api.gateway.GatewayProtocol.*;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.gateway.GatewayService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ActionRegistryTest {
    private final GatewayService gateways = mock(GatewayService.class);
    private final ActionRegistry registry = new ActionRegistry(gateways, new ObjectMapper());
    @AfterEach void clear() { SecurityContext.clear(); }
    @Test void catalogUsesRemoteMetadataWithoutLocalBeans() {
        var provider = provider(true); when(gateways.catalog()).thenReturn(List.of(provider)); when(gateways.byCode("orders")).thenReturn(provider);
        assertEquals("订单网关", registry.listSubjects().iterator().next().getName());
        var action = registry.getAction("orders", "send");
        assertFalse(action.isVoidReturn()); assertEquals("id", action.getParams().getFirst().getName());
        assertNull(registry.getAction("orders", "missing"));
    }
    @Test void disabledAndUnknownGatewaysAreNotActions() {
        when(gateways.byCode("orders")).thenReturn(provider(false));
        assertNull(registry.getSubject("orders")); assertNull(registry.getSubject("unknown"));
    }
    @Test void authoringCannotReadAnotherTenantsGateway() {
        LoginUser user = new LoginUser(); user.setTenantId(2L); user.setUserId(1L); SecurityContext.set(user);
        when(gateways.byCode("orders")).thenReturn(provider(true));
        assertThrows(com.yicore.common.exception.BizException.class, () -> registry.getAction("orders", "send"));
    }
    private static GatewayService.Provider provider(boolean enabled) {
        return new GatewayService.Provider(1, 1, "orders", "订单网关", "", "key", "cipher", enabled,
                List.of(new Action("send", "发送", "", false, List.of(new Param("id", "编号", "string", true, List.of(), "", "")))), 0, 1);
    }
}
