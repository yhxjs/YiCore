/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.config.InteractionTargetValidator;
import com.yicore.engine.interaction.config.ResolvedInteractionKey;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.web.EncryptedWebhookArgumentResolver;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.runtime.http.transport.OutboundHttpTargetRejectedException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import com.yicore.engine.util.PayloadSanitizeUtil;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeUnit;

@Component
public class HttpEncryptedWebhookCallbackSender implements EncryptedWebhookCallbackSender {

    private static final Logger log =
            LoggerFactory.getLogger(HttpEncryptedWebhookCallbackSender.class);
    private static final int ERROR_MAX_BYTES = 1000;

    public static final String HEADER_TRACE_ID = "X-YiCore-Trace-Id";
    public static final String HEADER_EVENT = "X-YiCore-Event";
    public static final String HEADER_DELIVERY_KEY = "X-YiCore-Delivery-Key";
    public static final String HEADER_CONSUMER_CODE =
            EncryptedWebhookArgumentResolver.CONSUMER_CODE_HEADER;
    public static final String EVENT_CHAIN_FINISHED = "chain.finished";

    private final InteractionConsumerService consumerService;
    private final InteractionOwnKeyService ownKeyService;
    private final InteractionCryptoService crypto;
    private final ObjectMapper objectMapper;
    private final InteractionCallbackTargetPolicy callbackTargetPolicy;
    private final OutboundHttpTransport transport;
    private final int connectTimeoutMs;
    private final int requestTimeoutMs;
    private OperationalMetrics operationalMetrics;

    @Autowired
    public HttpEncryptedWebhookCallbackSender(
            ExecutionProperties properties,
            InteractionConsumerService consumerService,
            InteractionOwnKeyService ownKeyService,
            InteractionCryptoService crypto,
            ObjectMapper objectMapper,
            InteractionCallbackTargetPolicy callbackTargetPolicy,
            OutboundHttpTransport transport) {
        this.consumerService = consumerService;
        this.ownKeyService = ownKeyService;
        this.crypto = crypto;
        this.objectMapper = objectMapper;
        this.callbackTargetPolicy = Objects.requireNonNull(
                callbackTargetPolicy, "callbackTargetPolicy");
        this.transport = Objects.requireNonNull(transport, "transport");
        ExecutionProperties.Callback callback = properties.getCallback();
        this.connectTimeoutMs = Math.max(1, callback.getConnectTimeoutMs());
        this.requestTimeoutMs = Math.max(1, callback.getReadTimeoutMs());
    }

    @Autowired(required = false)
    void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    @Override
    public CallbackAttemptResult sendOnce(
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            Long execId,
            String deliveryKey) {
        long preparationStartedNanos = System.nanoTime();
        DeliveryMaterial material;
        try {
            material = prepare(context, callbackPath, payload, deliveryKey);
        } catch (TransientDataAccessException | RecoverableDataAccessException
                 | DataAccessResourceFailureException exception) {
            recordAttempt("error", preparationStartedNanos);
            // 存储错误的消息可能含 SQL 或凭证，只记录类型；永久配置错误仍由 worker 终止投递。
            log.warn("encrypted callback preparation storage unavailable execId={} failureType={}",
                    execId, exception.getClass().getName());
            return failure(CallbackDeliveryOutcome.RETRYABLE, null,
                    "PREPARATION_STORAGE_UNAVAILABLE", "callback preparation storage unavailable");
        }
        long startedNanos = System.nanoTime();
        try {
            OutboundHttpTransport.ValidatedTarget target =
                    callbackTargetPolicy.validateTarget(
                            material.urlTemplate(), callbackPath,
                            remainingMillis(startedNanos, requestTimeoutMs));
            OutboundHttpTransport.Response response = transport.execute(
                    new OutboundHttpTransport.Request(
                            OutboundHttpTransport.Purpose.ENCRYPTED_CALLBACK,
                            material.urlTemplate(),
                            target.url(),
                            "POST",
                            material.headers(),
                            material.jsonBody(),
                            connectTimeoutMs,
                            remainingMillis(startedNanos, requestTimeoutMs),
                            OutboundHttpTransport.ResponseMode.DISCARD_BODY,
                            target));
            int status = response.status();
            if (status >= 200 && status < 300) {
                recordAttempt("success", startedNanos);
                return new CallbackAttemptResult(CallbackDeliveryOutcome.DELIVERED,
                        status, null, null);
            }
            recordAttempt("non_2xx", startedNanos);
            if (retryableHttpStatus(status)) {
                log.warn("encrypted callback retryable status execId={} status={}",
                        execId, status);
                return failure(CallbackDeliveryOutcome.RETRYABLE, status,
                        "HTTP_RETRYABLE", "callback returned HTTP " + status);
            }
            log.warn("encrypted callback permanent status execId={} status={}",
                    execId, status);
            return failure(CallbackDeliveryOutcome.PERMANENT, status,
                    "HTTP_PERMANENT", "callback returned HTTP " + status);
        } catch (OutboundHttpTargetRejectedException exception) {
            recordAttempt("error", startedNanos);
            log.warn("encrypted callback target rejected execId={}: {}",
                    execId, safeError(exception.getMessage()));
            return failure(CallbackDeliveryOutcome.PERMANENT, null,
                    "TARGET_REJECTED", exception.getMessage());
        } catch (Exception exception) {
            recordAttempt("error", startedNanos);
            log.warn("encrypted callback transport failure execId={}: {}",
                    execId, safeError(exception.getMessage()));
            return failure(CallbackDeliveryOutcome.RETRYABLE, null,
                    "TRANSPORT_ERROR", exception.getMessage());
        }
    }

    private static int remainingMillis(long startedNanos, int timeoutMs)
            throws InterruptedIOException {
        long remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                - (System.nanoTime() - startedNanos);
        if (remainingNanos <= 0) {
            throw new java.net.SocketTimeoutException("Callback request timed out");
        }
        return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
    }

    private DeliveryMaterial prepare(
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            String deliveryKey) {
        if (context == null) {
            throw new IllegalArgumentException("webhook context cannot be null");
        }
        String stableKey = StringUtils.trimToNull(deliveryKey);
        if (stableKey == null) {
            throw new IllegalArgumentException("deliveryKey cannot be blank");
        }
        YcInteractionConsumer consumer = consumerService.requireEnabled(context.consumerCode());
        if (!Objects.equals(consumer.getTenantId(), context.tenantId())) throw new IllegalStateException("consumer tenant changed before callback");
        InteractionCryptoSuite suite = InteractionCryptoSuite.of(consumer.getCryptoSuite());
        if (suite != context.cryptoSuite()) {
            throw new IllegalStateException("consumer crypto suite changed before callback");
        }
        InteractionTargetValidator.validatePath(callbackPath);
        ResolvedInteractionKey ownKey = ownKeyService.resolve(context.consumerCode(), suite);
        InteractionEnvelope envelope = crypto.encrypt(
                suite,
                context.consumerCode(),
                payload != null ? payload : new CallbackPayload(),
                InteractionPemCodec.decode(consumer.getConsumerPublicKey()),
                ownKey.privateKey());
        String jsonBody;
        try {
            jsonBody = objectMapper.writeValueAsString(envelope);
        } catch (Exception exception) {
            throw new IllegalStateException("encrypted callback serialization failed", exception);
        }

        Map<String, String> headers = new HashMap<>(5);
        headers.put("Content-Type", "application/json");
        headers.put(HEADER_CONSUMER_CODE, context.consumerCode());
        headers.put(HEADER_EVENT, EVENT_CHAIN_FINISHED);
        headers.put(HEADER_DELIVERY_KEY, stableKey);
        if (payload != null && StringUtils.isNotBlank(payload.getTraceId())) {
            headers.put(HEADER_TRACE_ID, payload.getTraceId());
        }
        return new DeliveryMaterial(
                consumer.getCallbackOrigin(), jsonBody, Map.copyOf(headers));
    }

    private static boolean retryableHttpStatus(int status) {
        return status == 408 || status == 429 || status >= 500 && status < 600;
    }

    private static CallbackAttemptResult failure(
            CallbackDeliveryOutcome outcome,
            Integer httpStatus,
            String errorCode,
            String errorMessage) {
        return new CallbackAttemptResult(
                outcome, httpStatus, errorCode, safeError(errorMessage));
    }

    private static String safeError(String message) {
        return PayloadSanitizeUtil.sanitizeAndTruncate(
                StringUtils.defaultIfBlank(message, "unknown callback failure"),
                ERROR_MAX_BYTES);
    }

    private void recordAttempt(String outcome, long startedNanos) {
        if (operationalMetrics != null) {
            operationalMetrics.recordCallbackAttempt(
                    outcome, System.nanoTime() - startedNanos);
        }
    }

    private record DeliveryMaterial(
            String urlTemplate,
            String jsonBody,
            Map<String, String> headers) {
    }
}
