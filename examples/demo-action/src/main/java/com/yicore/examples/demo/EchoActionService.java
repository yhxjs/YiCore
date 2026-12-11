/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.examples.demo;

import com.yicore.api.action.ActionMethod;
import com.yicore.api.action.ActionParam;
import com.yicore.api.action.ActionSubject;

import java.util.Map;

/**
 * 独立业务应用的网关动作，通过 GatewayClient 主动向 YiCore 注册。
 */
@ActionSubject(
        code = "demo_echo",
        name = "示例回声网关",
        type = "DEMO",
        desc = "examples/demo-action 独立 HTTP RPC 应用")
public class EchoActionService {

    @ActionMethod(code = "echo", name = "回声", desc = "原样返回 message")
    public Map<String, Object> echo(
            @ActionParam(name = "message", label = "消息", required = true, defaultValue = "hello")
            String message) {
        return Map.of(
                "subject", "demo_echo",
                "instance", System.getenv().getOrDefault("YICORE_GATEWAY_INSTANCE", "demo-1"),
                "message", message == null ? "" : message,
                "ts", System.currentTimeMillis());
    }

    @ActionMethod(code = "notify", name = "占位通知", desc = "演示第二个动作，仅记日志级回执")
    public Map<String, Object> notify(
            @ActionParam(name = "channel", label = "渠道",
                    enumOptions = {"LOG", "CONSOLE"}, defaultValue = "LOG") String channel,
            @ActionParam(name = "content", label = "内容") String content) {
        return Map.of(
                "ok", true,
                "channel", channel == null ? "LOG" : channel,
                "content", content == null ? "" : content);
    }
}
