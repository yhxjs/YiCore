/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.ws;

import java.util.Collection;

/**
 * WebSocket 消息推送。
 * 当前无生产实现（唯一实现 {@link NoOpWsHub} 静默丢弃），装配点见 yicore-server 的 {@code YicoreBootstrapConfig}。
 */
public interface WsHub {

    void sendToUsers(Collection<Long> userIds, WsMessage message);
}
