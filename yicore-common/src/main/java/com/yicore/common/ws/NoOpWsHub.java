/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.ws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;

/**
 * 空实现：无 WebSocket 时默认注入，仅打 debug 日志。
 */
public class NoOpWsHub implements WsHub {

    private static final Logger log = LoggerFactory.getLogger(NoOpWsHub.class);

    @Override
    public void sendToUsers(Collection<Long> userIds, WsMessage message) {
        if (log.isDebugEnabled()) {
            log.debug("NoOpWsHub drop message type={} users={}",
                    message != null ? message.getType() : null, userIds);
        }
    }
}
