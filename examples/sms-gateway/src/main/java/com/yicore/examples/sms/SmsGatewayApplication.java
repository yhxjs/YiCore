/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.examples.sms;

import com.yicore.gateway.GatewayClient;
import java.util.concurrent.CountDownLatch;

public final class SmsGatewayApplication {
    private SmsGatewayApplication() { }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("YICORE_GATEWAY_PORT", "9091"));
        String instance = System.getenv().getOrDefault("YICORE_GATEWAY_INSTANCE", "sms-demo-1");
        var gateway = new GatewayClient(new GatewayClient.Config(
                required("YICORE_PLATFORM_URL"), "demo_sms", instance, required("YICORE_GATEWAY_ENDPOINT"),
                System.getenv().getOrDefault("YICORE_GATEWAY_BIND", "0.0.0.0"), port,
                required("YICORE_GATEWAY_KEY"), required("YICORE_GATEWAY_SECRET"), GatewayClient.Config.DEFAULT_NONCE_CAPACITY), new SmsActions(instance));
        Runtime.getRuntime().addShutdownHook(new Thread(gateway::close));
        gateway.start();
        System.out.println("短信 demo 已启动，正在主动注册。实例: " + instance + "，端口: " + port);
        new CountDownLatch(1).await();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请配置环境变量 " + name);
        return value;
    }
}
