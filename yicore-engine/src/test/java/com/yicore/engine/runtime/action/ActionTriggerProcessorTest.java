/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.api.gateway.GatewaySignatures;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.engine.gateway.GatewayService;
import com.yicore.engine.runtime.error.ActionExecutionFailure;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import com.yicore.engine.runtime.normalize.ActionTriggerConfig;
import com.yicore.engine.runtime.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static com.yicore.api.gateway.GatewayProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ActionTriggerProcessorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final GatewayService gateways = mock(GatewayService.class);
    private final OutboundHttpTransport http = mock(OutboundHttpTransport.class);
    private final ActionTriggerProcessor processor = new ActionTriggerProcessor(gateways, json, http);
    private final String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
    private GatewayService.Provider provider;
    private static final ExecutionControl CONTROL = new ExecutionControl() { public void checkpoint() { } public long remainingMillis() { return 2000; } };
    @BeforeEach void setup() {
        provider = new GatewayService.Provider(1, 1, "orders", "Orders", "", "key", "cipher", true,
                List.of(new Action("send", "发送", "", false, List.of(new Param("id", "编号", "number", true, List.of(), "", ""), new Param("enabled", "启用", "boolean", false, List.of(), "true", "")))), 0, 1);
        when(gateways.select("orders", GatewayService.RouteStrategy.RANDOM)).thenReturn(new GatewayService.Target(provider,
                new GatewayService.Instance("a", "http://127.0.0.1:9090/rpc", "127.0.0.1", Instant.now(), Instant.now(), true)));
        when(gateways.secret(provider)).thenReturn(secret);
    }
    @Test void signsRemoteJsonAndPassesStrategyAndBudget() throws Exception {
        when(http.execute(any())).thenAnswer(invocation -> {
            OutboundHttpTransport.Request request = invocation.getArgument(0);
            assertEquals(OutboundHttpTransport.Purpose.GATEWAY_RPC, request.purpose());
            assertTrue(request.requestTimeoutMs() <= 2000);
            assertTrue(GatewaySignatures.verify(secret, "REQUEST", "key", request.headers().get(TIME), request.headers().get(NONCE), request.body().getBytes(java.nio.charset.StandardCharsets.UTF_8), request.headers().get(SIGNATURE)));
            Request rpc = json.readValue(request.body(), Request.class);
            assertEquals("a", rpc.instanceId());
            assertEquals(Map.of("id", 7, "enabled", true), rpc.payload().get("params"));
            return response(request, true, rpc.requestId(), Map.of("receipt", "done"), true);
        });
        assertEquals(Map.of("receipt", "done"), execute(Map.of("id", "7")));
        verify(gateways).select("orders", GatewayService.RouteStrategy.RANDOM); verify(http).execute(any());
    }
    @Test void missingOrInvalidParametersNeverSendHttp() {
        assertFalse(assertThrows(ActionExecutionFailure.class, () -> execute(Map.of())).retryable());
        assertThrows(ActionExecutionFailure.class, () -> execute(Map.of("id", "no")));
        verifyNoInteractions(http);
    }
    @Test void rejectsForgedResponseAndWrongRequestId() throws Exception {
        when(http.execute(any())).thenAnswer(i -> response(i.getArgument(0), true, "wrong", Map.of(), false));
        assertThrows(ActionExecutionFailure.class, () -> execute(Map.of("id", 7)));
        when(http.execute(any())).thenAnswer(i -> response(i.getArgument(0), true, "wrong", Map.of(), true));
        assertThrows(ActionExecutionFailure.class, () -> execute(Map.of("id", 7)));
    }
    @Test void businessFailureAndTransportTimeoutAreNotRetried() throws Exception {
        when(http.execute(any())).thenAnswer(i -> { OutboundHttpTransport.Request r = i.getArgument(0); return response(r, false, r.headers().get(NONCE), null, true); });
        assertFalse(assertThrows(ActionExecutionFailure.class, () -> execute(Map.of("id", 7))).retryable());
        verify(http, times(1)).execute(any());
        reset(http); when(http.execute(any())).thenThrow(new java.net.SocketTimeoutException());
        assertFalse(assertThrows(ActionExecutionFailure.class, () -> execute(Map.of("id", 7))).retryable());
        verify(http, times(1)).execute(any());
    }
    @Test void expiredBudgetNeverSendsHttp() {
        var expired = new ExecutionControl() { public void checkpoint() { } public long remainingMillis() { return 0; } };
        assertThrows(ActionExecutionFailure.class, () -> processor.execute(config(Map.of("id", 1)), expired));
        verifyNoInteractions(http);
    }
    @Test void changedParameterContractIsRejectedBeforeAnyHttpRequest() throws Exception {
        var published = config(Map.of("id", "7"));
        var changed = new GatewayService.Provider(1, 1, "orders", "Orders", "", "key", "cipher", true,
                List.of(new Action("send", "发送", "", false, List.of(new Param("id", "编号", "string", true, List.of(), "", "")))), 0, 1);
        when(gateways.select("orders", GatewayService.RouteStrategy.RANDOM)).thenReturn(new GatewayService.Target(changed,
                new GatewayService.Instance("b", "http://127.0.0.1:9090/rpc", "127.0.0.1", Instant.now(), Instant.now(), true)));
        when(gateways.secret(changed)).thenReturn(secret);
        when(http.execute(any())).thenAnswer(i -> { OutboundHttpTransport.Request r = i.getArgument(0); return response(r, true, r.headers().get(NONCE), Map.of("receipt", "done"), true); });
        assertThrows(com.yicore.engine.runtime.error.ComponentProcessingFailure.class, () -> processor.execute(published, CONTROL));
        verifyNoInteractions(http);
    }
    @Test void signedEndpointContractFailuresCannotBeSuppressedAsBusinessFailures() throws Exception {
        var published = new ActionTriggerConfig("orders", "send", Map.of("id", "7"), false, false,
                GatewayService.RouteStrategy.RANDOM, GatewayActionContract.hash(provider.actions().getFirst()));
        for (String code : List.of("CONTRACT_MISMATCH", "ACTION_MISSING")) {
            doAnswer(i -> {
                OutboundHttpTransport.Request r = i.getArgument(0);
                return response(r, false, r.headers().get(NONCE), null, true, code);
            }).when(http).execute(any());
            var failure = assertThrows(com.yicore.engine.runtime.error.ComponentProcessingFailure.class,
                    () -> processor.execute(published, CONTROL));
            assertFalse(failure instanceof ActionExecutionFailure);
            assertFalse(failure.retryable());
        }
        verify(http, times(2)).execute(any());
    }
    private Object execute(Map<String, Object> params) { return processor.execute(config(params), CONTROL); }
    private ActionTriggerConfig config(Map<String, Object> params) { return new ActionTriggerConfig("orders", "send", params, true, false, GatewayService.RouteStrategy.RANDOM, GatewayActionContract.hash(provider.actions().getFirst())); }
    private OutboundHttpTransport.Response response(OutboundHttpTransport.Request request, boolean success, String id, Object data, boolean signed) throws Exception {
        return response(request, success, id, data, signed, success ? "OK" : "ACTION_FAILED");
    }
    private OutboundHttpTransport.Response response(OutboundHttpTransport.Request request, boolean success, String id, Object data, boolean signed, String code) throws Exception {
        byte[] body = json.writeValueAsBytes(new Response(VERSION, id, success, code, "", data));
        return new OutboundHttpTransport.Response(200, new String(body, java.nio.charset.StandardCharsets.UTF_8), Map.of(SIGNATURE.toLowerCase(Locale.ROOT), signed ? GatewaySignatures.sign(secret, "RESPONSE", "key", request.headers().get(TIME), request.headers().get(NONCE), body) : "invalid"));
    }
}
