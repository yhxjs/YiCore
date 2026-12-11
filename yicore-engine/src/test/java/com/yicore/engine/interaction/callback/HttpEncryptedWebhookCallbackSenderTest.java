/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackAttemptResult;
import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.config.InteractionScopeType;
import com.yicore.engine.interaction.config.ResolvedInteractionKey;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.runtime.http.transport.OutboundHttpTargetRejectedException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackDeliveryOutcome.DELIVERED;
import static com.yicore.runtime.trace.RedactingTraceSink.REDACTED;
import static com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackDeliveryOutcome.PERMANENT;
import static com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackDeliveryOutcome.RETRYABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HttpEncryptedWebhookCallbackSenderTest {

    private static final String CONSUMER_CODE = "settlement";
    private static final Long EXEC_ID = 42L;
    private static final String DELIVERY_KEY = "delivery-key-42";
    private static final String PUBLIC_CALLBACK_ORIGIN = "https://93.184.216.34";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InteractionCryptoService crypto = new InteractionCryptoService(objectMapper);
    private final InteractionConsumerService consumerService =
            mock(InteractionConsumerService.class);
    private final InteractionOwnKeyService ownKeyService =
            mock(InteractionOwnKeyService.class);

    private ExecutionProperties properties;
    private InteractionKeyPair consumerKeys;
    private InteractionKeyPair serverKeys;
    private WebhookRequestContext context;
    private CallbackPayload payload;

    @BeforeEach
    void setUp() {
        properties = new ExecutionProperties();
        consumerKeys = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        serverKeys = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        context = new WebhookRequestContext(
                CONSUMER_CODE,
                InteractionCryptoSuite.RSA_AES,
                "server-fingerprint",
                Instant.parse("2026-08-05T00:00:00Z"), 1L);
        payload = new CallbackPayload();
        payload.setTraceId("trace-42");
        payload.setExecId(EXEC_ID);
        payload.setChainName("orderChain");
        payload.setSuccess(true);
        payload.setStatus("SUCCESS");
        payload.setIdempotencyKey("order-O1");
        configureConsumer(PUBLIC_CALLBACK_ORIGIN);
    }

    @Test
    void postsEncryptedEnvelopeWithStableDeliveryKey() throws Exception {
        AtomicReference<OutboundHttpTransport.Request> delivered = new AtomicReference<>();
        HttpEncryptedWebhookCallbackSender sender = sender(request -> {
            delivered.set(request);
            return new OutboundHttpTransport.Response(204, "ignored");
        });

        CallbackAttemptResult result = sender.sendOnce(
                context, "/api/yicore/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(DELIVERED);
        assertThat(result.httpStatus()).isEqualTo(204);
        assertThat(result.errorCode()).isNull();
        assertThat(result.errorMessage()).isNull();
        OutboundHttpTransport.Request request = delivered.get();
        assertThat(request.purpose())
                .isEqualTo(OutboundHttpTransport.Purpose.ENCRYPTED_CALLBACK);
        assertThat(request.urlTemplate()).isEqualTo(PUBLIC_CALLBACK_ORIGIN);
        assertThat(request.resolvedUrl())
                .isEqualTo(PUBLIC_CALLBACK_ORIGIN + "/api/yicore/result");
        assertThat(request.connectTimeoutMs()).isEqualTo(3000);
        assertThat(request.requestTimeoutMs()).isPositive().isLessThanOrEqualTo(5000);
        assertThat(request.responseMode())
                .isEqualTo(OutboundHttpTransport.ResponseMode.DISCARD_BODY);
        assertThat(request.headers())
                .containsEntry("X-YiCore-Consumer-Code", CONSUMER_CODE)
                .containsEntry("X-YiCore-Trace-Id", "trace-42")
                .containsEntry("X-YiCore-Event", "chain.finished")
                .containsEntry("X-YiCore-Delivery-Key", DELIVERY_KEY);
        InteractionEnvelope envelope = objectMapper.readValue(
                request.body(), InteractionEnvelope.class);
        CallbackPayload opened = crypto.decrypt(
                InteractionCryptoSuite.RSA_AES,
                CONSUMER_CODE,
                envelope,
                serverKeys.publicKey(),
                consumerKeys.privateKey(),
                CallbackPayload.class);
        assertThat(opened.getChainName()).isEqualTo("orderChain");
        assertThat(request.body()).doesNotContain("orderChain");
    }

    @Test
    void transferredConsumerCannotReceiveThePreviousTenantsResult() {
        consumerService.requireEnabled(CONSUMER_CODE).setTenantId(2L);
        OutboundHttpTransport transport = mock(OutboundHttpTransport.class);
        assertThatThrownBy(() -> sender(transport).sendOnce(context, "/result", payload, EXEC_ID, DELIVERY_KEY))
                .isInstanceOf(IllegalStateException.class).hasMessage("consumer tenant changed before callback");
        verifyNoInteractions(transport, ownKeyService);
    }

    @Test
    void preservesConfiguredHttpsPortInTheValidatedTransportTarget() {
        configureConsumer("https://callback.example:8443");
        AtomicReference<OutboundHttpTransport.Request> delivered = new AtomicReference<>();
        InteractionCallbackTargetPolicy policy = new InteractionCallbackTargetPolicy(
                host -> new java.net.InetAddress[]{
                        java.net.InetAddress.getByName("93.184.216.34")
                });
        HttpEncryptedWebhookCallbackSender sender = sender(request -> {
            delivered.set(request);
            return new OutboundHttpTransport.Response(204, "");
        }, policy);

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(DELIVERED);
        assertThat(delivered.get().validatedTarget()).isNotNull();
        assertThat(delivered.get().validatedTarget().url())
                .isEqualTo("https://callback.example:8443/result");
    }

    @Test
    void slowDnsExpiresCallbackBudgetBeforeTransportRuns() {
        configureConsumer("https://callback.example");
        properties.getCallback().setReadTimeoutMs(50);
        InteractionCallbackTargetPolicy policy = new InteractionCallbackTargetPolicy(host -> {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return new java.net.InetAddress[]{java.net.InetAddress.getByName("93.184.216.34")};
        });
        OutboundHttpTransport transport = mock(OutboundHttpTransport.class);
        HttpEncryptedWebhookCallbackSender sender = sender(transport, policy);

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(RETRYABLE);
        verifyNoInteractions(transport);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://attacker.example/result",
            "//attacker.example/result",
            "/result?redirect=https://attacker.example",
            "/result#fragment",
            "/%252e%252e/admin",
            "/safe\\..\\admin"
    })
    void rejectsCallerControlledOrAmbiguousCallbackPaths(String callbackPath) {
        OutboundHttpTransport transport = mock(OutboundHttpTransport.class);
        HttpEncryptedWebhookCallbackSender sender = sender(transport);

        assertThatThrownBy(() -> sender.sendOnce(
                context, callbackPath, payload, EXEC_ID, DELIVERY_KEY))
                .isInstanceOf(EnginePlatformException.class);

        verifyNoInteractions(transport);
    }

    @Test
    void rejectsPrivateCallbackTargetWithoutPosting() {
        configureConsumer("https://127.0.0.1");
        HttpEncryptedWebhookCallbackSender sender = sender(request -> {
            throw new OutboundHttpTargetRejectedException();
        });

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(PERMANENT);
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorCode()).isEqualTo("TARGET_REJECTED");
    }

    @Test
    void classifiesCallbackDnsFailureAsRetryableWithoutPosting() {
        configureConsumer("https://does-not-exist.invalid");
        HttpEncryptedWebhookCallbackSender sender = sender(request -> {
            throw new UnknownHostException("does-not-exist.invalid");
        });

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(RETRYABLE);
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorCode()).isEqualTo("TRANSPORT_ERROR");
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 503})
    void classifiesRetryableHttpFailures(int status) {
        HttpEncryptedWebhookCallbackSender sender =
                sender(request -> new OutboundHttpTransport.Response(status, ""));

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(RETRYABLE);
        assertThat(result.httpStatus()).isEqualTo(status);
        assertThat(result.errorCode()).isEqualTo("HTTP_RETRYABLE");
    }

    @ParameterizedTest
    @ValueSource(ints = {300, 400, 401, 404, 409})
    void classifiesPermanentHttpFailures(int status) {
        HttpEncryptedWebhookCallbackSender sender =
                sender(request -> new OutboundHttpTransport.Response(status, ""));

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(PERMANENT);
        assertThat(result.httpStatus()).isEqualTo(status);
        assertThat(result.errorCode()).isEqualTo("HTTP_PERMANENT");
    }

    @Test
    void classifiesAndSanitizesTransportFailure() {
        HttpEncryptedWebhookCallbackSender sender = sender(request -> {
            throw new java.io.IOException("reset {\"token\":\"secret-value\"}");
        });

        CallbackAttemptResult result = sender.sendOnce(
                context, "/result", payload, EXEC_ID, DELIVERY_KEY);

        assertThat(result.outcome()).isEqualTo(RETRYABLE);
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorCode()).isEqualTo("TRANSPORT_ERROR");
        assertThat(result.errorMessage()).contains(REDACTED).doesNotContain("secret-value");
        assertThat(result.errorMessage().getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(1_000);
    }

    private HttpEncryptedWebhookCallbackSender sender(
            OutboundHttpTransport transport) {
        return sender(transport, new InteractionCallbackTargetPolicy());
    }

    private HttpEncryptedWebhookCallbackSender sender(
            OutboundHttpTransport transport,
            InteractionCallbackTargetPolicy callbackTargetPolicy) {
        return new HttpEncryptedWebhookCallbackSender(
                properties,
                consumerService,
                ownKeyService,
                crypto,
                objectMapper,
                callbackTargetPolicy,
                transport);
    }

    private void configureConsumer(String callbackOrigin) {
        YcInteractionConsumer consumer = new YcInteractionConsumer(); consumer.setTenantId(1L);
        consumer.setConsumerCode(CONSUMER_CODE);
        consumer.setCryptoSuite(InteractionCryptoSuite.RSA_AES.name());
        consumer.setCallbackOrigin(callbackOrigin);
        consumer.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(consumerKeys.publicKey()));
        consumer.setEnable(1);
        when(consumerService.requireEnabled(CONSUMER_CODE)).thenReturn(consumer);
        when(ownKeyService.resolve(CONSUMER_CODE, InteractionCryptoSuite.RSA_AES))
                .thenReturn(new ResolvedInteractionKey(
                        InteractionScopeType.GLOBAL,
                        InteractionOwnKeyService.GLOBAL_SCOPE_REF,
                        InteractionCryptoSuite.RSA_AES,
                        serverKeys.publicKey(),
                        serverKeys.privateKey(),
                        "server-fingerprint"));
    }
}
