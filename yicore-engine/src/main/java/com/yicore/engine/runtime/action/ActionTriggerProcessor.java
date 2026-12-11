/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.api.gateway.GatewayProtocol;
import com.yicore.api.gateway.GatewaySignatures;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.gateway.GatewayService;
import com.yicore.engine.runtime.error.ActionExecutionFailure;
import com.yicore.engine.runtime.http.transport.HttpOutboundUrlPolicy;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import com.yicore.engine.runtime.normalize.ActionTriggerConfig;
import com.yicore.engine.runtime.support.ExecutionControl;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.value.PlainJsonValues;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.yicore.api.gateway.GatewayProtocol.*;

@Component
public final class ActionTriggerProcessor {
    private final GatewayService gateways;
    private final ObjectMapper json;
    private final OutboundHttpTransport http;
    private final HttpOutboundUrlPolicy urlPolicy = new HttpOutboundUrlPolicy();

    public ActionTriggerProcessor(GatewayService gateways, ObjectMapper json, OutboundHttpTransport http) {
        this.gateways = gateways; this.json = json; this.http = http;
    }

    public Object execute(ActionTriggerConfig config, ExecutionControl control) {
        long started = System.nanoTime();
        try {
            control.checkpoint();
            var target = gateways.select(config.subjectCode(), config.routeStrategy());
            var provider = target.provider();
            var action = provider.actions().stream().filter(a -> a.code().equals(config.actionCode())).findFirst()
                    .orElseThrow(ActionTriggerProcessor::contractMismatch);
            if (!config.actionContractHash().equals(GatewayActionContract.hash(action)) || config.voidReturn() != action.voidReturn())
                throw contractMismatch();
            var params = new LinkedHashMap<String, Object>();
            for (var param : action.params()) {
                Object raw = config.params().get(param.name());
                if (raw == null && param.defaultValue() != null && !param.defaultValue().isBlank()) raw = param.defaultValue();
                Object value = raw;
                if (param.required() && (value == null || value instanceof String s && s.isBlank())) throw new IllegalArgumentException("缺少动作参数: " + param.name());
                value = coerce(value, param.type());
                if (value != null && !param.enumOptions().isEmpty() && !param.enumOptions().contains(String.valueOf(value))) throw new IllegalArgumentException("动作参数不在允许选项中: " + param.name());
                params.put(param.name(), value);
            }
            String nonce = UUID.randomUUID().toString(), timestamp = Long.toString(System.currentTimeMillis());
            String key = provider.accessKey(), secret = gateways.secret(provider), url = target.instance().endpoint();
            var request = new Request(VERSION, nonce, "INVOKE", config.subjectCode(), target.instance().instanceId(),
                    Map.of("actionCode", config.actionCode(), "actionContractHash", config.actionContractHash(), "params", params));
            byte[] body = json.writeValueAsBytes(request);
            if (body.length > MAX_BYTES) throw new IllegalArgumentException("网关请求过大");
            var validated = urlPolicy.validateGateway(url, timeout(control, started));
            int remaining = timeout(control, started);
            var response = http.execute(new OutboundHttpTransport.Request(OutboundHttpTransport.Purpose.GATEWAY_RPC,
                    url, url, "POST", Map.of("Content-Type", "application/json", KEY, key, TIME, timestamp, NONCE, nonce,
                    SIGNATURE, GatewaySignatures.sign(secret, "REQUEST", key, timestamp, nonce, body)),
                    new String(body, StandardCharsets.UTF_8), Math.min(3000, remaining), remaining,
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY, validated));
            control.checkpoint();
            byte[] responseBody = response.body().getBytes(StandardCharsets.UTF_8);
            if (!GatewaySignatures.verify(secret, "RESPONSE", key, timestamp, nonce, responseBody, response.headers().get(SIGNATURE.toLowerCase(Locale.ROOT)))) throw new IllegalArgumentException("网关响应签名无效");
            var result = json.readValue(responseBody, Response.class);
            if (!VERSION.equals(result.version()) || !nonce.equals(result.requestId())) throw new IllegalArgumentException("网关响应协议不匹配");
            if ("CONTRACT_MISMATCH".equals(result.code()) || "ACTION_MISSING".equals(result.code())) throw contractMismatch();
            if (response.status() != 200 || !result.success()) throw new IllegalStateException("网关动作失败 [" + result.code() + "]: " + result.message());
            return action.voidReturn() ? null : PlainJsonValues.immutableCopy(result.data());
        } catch (RuntimeFailure failure) { throw failure; }
        catch (ComponentProcessingFailure failure) { throw failure; }
        catch (Exception failure) { throw new ActionExecutionFailure(failure); }
    }

    private static ComponentProcessingFailure contractMismatch() {
        return new ComponentProcessingFailure(ComponentFailureKind.CONFIGURATION, false,
                new IllegalStateException("网关动作契约已变化，请重新校验并发布"));
    }

    private static int timeout(ExecutionControl control, long started) {
        control.checkpoint();
        long remaining = Math.min(control.remainingMillis(), 30_000 - (System.nanoTime() - started) / 1_000_000);
        if (remaining <= 0) throw new IllegalStateException("网关调用已超时");
        return (int) remaining;
    }
    private Object coerce(Object value, String type) throws Exception {
        if (value == null) return null;
        return switch (type) {
            case "string" -> value instanceof String ? value : String.valueOf(value);
            case "number" -> new BigDecimal(String.valueOf(value));
            case "boolean" -> {
                if (!Set.of("true", "false").contains(String.valueOf(value).toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("布尔参数无效");
                yield Boolean.parseBoolean(String.valueOf(value));
            }
            case "json" -> value instanceof String text ? json.readValue(text, Object.class) : value;
            default -> throw new IllegalArgumentException("动作参数类型无效");
        };
    }
}
