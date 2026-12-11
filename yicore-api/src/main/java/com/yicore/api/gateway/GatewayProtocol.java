/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.api.gateway;

import java.util.List;
import java.util.Map;

/** 奕枢网关 HTTP RPC 的 JSON 契约，不依赖平台运行时或 Web 框架。 */
public final class GatewayProtocol {
    public static final String VERSION = "yicore-gateway/2";
    public static final String REGISTRY_PATH = "/api/gateway/rpc";
    public static final String KEY = "X-Yicore-Key";
    public static final String TIME = "X-Yicore-Timestamp";
    public static final String NONCE = "X-Yicore-Nonce";
    public static final String SIGNATURE = "X-Yicore-Signature";
    public static final int MAX_BYTES = 1_048_576;
    public static final int HEARTBEAT_SECONDS = 30;
    public static final int LEASE_SECONDS = 90;
    private GatewayProtocol() { }

    public record Request(String version, String requestId, String method, String gatewayCode,
                          String instanceId, Map<String, Object> payload) { }
    public record Response(String version, String requestId, boolean success, String code,
                           String message, Object data) { }
    public record Registration(String endpoint, List<Action> actions) { }
    public record Action(String code, String name, String desc, boolean voidReturn,
                         List<Param> params) { }
    public record Param(String name, String label, String type, boolean required,
                        List<String> enumOptions, String defaultValue, String desc) { }
}
