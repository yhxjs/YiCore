/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.api.gateway.GatewaySignatures;
import com.yicore.common.exception.BizException;
import com.yicore.common.web.TraceIdUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;

import static com.yicore.api.gateway.GatewayProtocol.*;

@RestController
public class GatewayRpcController {
    private static final Logger LOG = LoggerFactory.getLogger(GatewayRpcController.class);
    private final GatewayService service;
    private final ObjectMapper json;
    public GatewayRpcController(GatewayService service, ObjectMapper json) { this.service = service; this.json = json; }

    @PostMapping(value = REGISTRY_PATH, consumes = "application/json", produces = "application/json")
    public ResponseEntity<byte[]> rpc(HttpServletRequest http) throws IOException {
        String key = http.getHeader(KEY), timestamp = http.getHeader(TIME), nonce = http.getHeader(NONCE);
        String secret = null, requestId = "", phase = "REQUEST"; int status = 200; Response result;
        try {
            byte[] body = http.getInputStream().readNBytes(MAX_BYTES + 1);
            if (body.length > MAX_BYTES) throw new BizException(413, "网关请求过大");
            phase = "PROVIDER";
            var provider = service.byKey(key);
            phase = "CREDENTIAL";
            String candidate = service.secret(provider);
            if (!provider.enabled() || !GatewaySignatures.verify(candidate, "REQUEST", key, timestamp, nonce, body, http.getHeader(SIGNATURE))) throw new BizException(401, "网关鉴权失败");
            secret = candidate;
            requestId = nonce;
            phase = "NONCE";
            service.reserveNonce(key, nonce);
            Request request;
            try { request = json.readValue(body, Request.class); }
            catch (IOException e) { throw new BizException(400, "JSON 协议无效"); }
            if (request == null || !VERSION.equals(request.version()) || request.requestId() == null || !request.requestId().equals(nonce)
                    || request.method() == null || request.payload() == null) throw new BizException(400, "协议版本、请求标识或载荷无效");
            requestId = request.requestId();
            phase = "REGISTRY";
            result = new Response(VERSION, requestId, true, "OK", "", service.registry(provider, request, http.getRemoteAddr()));
        } catch (BizException e) {
            status = e.getCode(); result = new Response(VERSION, requestId, false, Integer.toString(status), e.getMessage(), null);
        } catch (RuntimeException e) {
            logFailure(phase, e);
            status = 503; result = new Response(VERSION, requestId, false, "UNAVAILABLE", "网关注册服务暂时不可用", null);
        }
        byte[] response = json.writeValueAsBytes(result);
        var builder = ResponseEntity.status(status).header("Content-Type", "application/json");
        if (secret != null) builder.header(SIGNATURE, GatewaySignatures.sign(secret, "RESPONSE", key, timestamp, nonce, response));
        return builder.body(response);
    }

    private static void logFailure(String phase, Throwable failure) {
        String traceId = TraceIdUtil.getOrCreate();
        if (!traceId.matches("[A-Za-z0-9_.:-]{1,128}")) traceId = "<invalid>";
        var types = new ArrayList<String>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable current = failure; current != null && types.size() < 32 && seen.add(current); current = current.getCause())
            types.add(current.getClass().getName());
        // Exception messages and Throwable arguments may contain credentials, SQL or request payloads.
        LOG.warn("gateway registry unavailable traceId={} phase={} exceptionTypes={}", traceId, phase, types);
    }
}
