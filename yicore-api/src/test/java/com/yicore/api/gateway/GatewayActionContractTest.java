/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.api.gateway;

import org.junit.jupiter.api.Test;
import java.util.List;
import static com.yicore.api.gateway.GatewayProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayActionContractTest {
    @Test void documentedWireVectorAndParameterOrderingAreStable() {
        var id = new Param("id", "订单号", "string", true, List.of(), "", "");
        assertEquals("d65b9892e80ffb61011c7b88afbd18e68ba170018e8ce7fba54e2607025e47c4",
                GatewayActionContract.hash(new Action("lookup", "查询订单", "", false, List.of(id))));
        var optional = new Param("optional", "Optional", "string", false, List.of(), null, "");
        var blank = new Param("optional", "Optional", "string", false, List.of(), " \t", "");
        assertEquals(GatewayActionContract.hash(new Action("lookup", "", "", false, List.of(id, optional))),
                GatewayActionContract.hash(new Action("lookup", "", "", false, List.of(blank, id))));
    }

    @Test void bindsEveryExecutionPropertyAndIgnoresPresentationAndSetOrdering() {
        var param = new Param("id", "ID", "string", false, List.of("a", "b"), "a", "help");
        var action = new Action("send", "Send", "help", false, List.of(param));
        String hash = GatewayActionContract.hash(action);
        assertEquals(hash, GatewayActionContract.hash(new Action("send", "Renamed", "new help", false,
                List.of(new Param("id", "New label", "string", false, List.of("b", "a", "a"), "a", "new help")))));
        for (Param changed : List.of(
                new Param("other", "ID", "string", false, param.enumOptions(), "a", "help"),
                new Param("id", "ID", "number", false, param.enumOptions(), "a", "help"),
                new Param("id", "ID", "string", true, param.enumOptions(), "a", "help"),
                new Param("id", "ID", "string", false, List.of("a"), "a", "help"),
                new Param("id", "ID", "string", false, param.enumOptions(), "b", "help")))
            assertNotEquals(hash, GatewayActionContract.hash(new Action("send", "Send", "help", false, List.of(changed))));
        assertNotEquals(hash, GatewayActionContract.hash(new Action("send", "Send", "help", true, List.of(param))));
        assertNotEquals(hash, GatewayActionContract.hash(new Action("send", "Send", "help", false, List.of())));
        assertNotEquals(hash, GatewayActionContract.hash(new Action("other", "Send", "help", false, List.of(param))));
    }
}
