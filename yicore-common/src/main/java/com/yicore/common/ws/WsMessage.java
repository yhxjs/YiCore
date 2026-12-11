/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.ws;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class WsMessage {

    private String type;

    private Object data;

    public static WsMessage of(String type, Object data) {
        WsMessage msg = new WsMessage();
        msg.setType(type);
        msg.setData(data);
        return msg;
    }
}
