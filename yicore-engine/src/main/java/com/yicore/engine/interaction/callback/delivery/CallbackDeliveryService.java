/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import cn.hutool.core.util.IdUtil;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackDispatcher;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.observability.OperationalMetrics;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

@Service
public class CallbackDeliveryService implements EncryptedWebhookCallbackDispatcher {

    private static final CallbackDeliveryEventType EVENT_TYPE =
            CallbackDeliveryEventType.CHAIN_FINISHED;
    private static final String KEY_NAMESPACE = "callback\n";

    private final YcCallbackDeliveryMapper mapper;
    private final CallbackDeliveryPayloadCodec codec;
    private final CallbackDeliveryLogMirror logMirror;
    private final ExecutionProperties properties;
    private final Clock clock;
    private OperationalMetrics operationalMetrics;

    @Autowired
    public CallbackDeliveryService(
            YcCallbackDeliveryMapper mapper,
            CallbackDeliveryPayloadCodec codec,
            CallbackDeliveryLogMirror logMirror,
            ExecutionProperties properties) {
        this(mapper, codec, logMirror, properties, Clock.systemUTC());
    }

    CallbackDeliveryService(
            YcCallbackDeliveryMapper mapper,
            CallbackDeliveryPayloadCodec codec,
            CallbackDeliveryLogMirror logMirror,
            ExecutionProperties properties,
            Clock clock) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.logMirror = Objects.requireNonNull(logMirror, "logMirror");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void dispatch(
            CallbackDeliverySource source,
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            Long execId) {
        enqueue(source, context, callbackPath, payload, execId);
    }

    @Transactional(rollbackFor = Exception.class)
    public YcCallbackDelivery enqueue(
            CallbackDeliverySource source,
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            Long execId) {
        CallbackDeliveryEnvelope envelope = validate(
                source, context, callbackPath, payload, execId);
        String deliveryKey = deliveryKey(context.consumerCode(), execId);
        try {
            YcCallbackDelivery existing = mapper.selectByExecution(
                    execId, EVENT_TYPE.name());
            if (existing != null) {
                return requireMatching(existing, deliveryKey);
            }

            Instant now = clock.instant();
            YcCallbackDelivery delivery = new YcCallbackDelivery();
            delivery.setDeliveryId(IdUtil.getSnowflakeNextId());
            delivery.setExecId(execId);
            delivery.setTraceId(payload.getTraceId());
            delivery.setSource(source.name());
            delivery.setEventType(EVENT_TYPE.name());
            delivery.setConsumerCode(context.consumerCode());
            delivery.setCallbackPath(envelope.callbackPath());
            delivery.setDeliveryKey(deliveryKey);
            delivery.setPayloadCiphertext(codec.encrypt(envelope));
            delivery.setStatus(CallbackDeliveryStatus.PENDING.name());
            delivery.setAttemptCount(0);
            delivery.setMaxAttempts(Math.max(
                    1, properties.getCallback().getMaxAttempts()));
            delivery.setNextAttemptAt(now);
            delivery.setCreateTime(now);
            delivery.setUpdateTime(now);
            if (mapper.insertPending(delivery) != 1) {
                throw persistenceFailure("回调交付记录未写入 Outbox", null);
            }
            logMirror.update(execId, 0, "PENDING");
            recordJob(source, "accepted");
            return delivery;
        } catch (DuplicateKeyException duplicate) {
            // A consistent read may retain the pre-insert snapshot under REPEATABLE READ.
            YcCallbackDelivery existing = mapper.selectByExecutionCurrent(
                    execId, EVENT_TYPE.name());
            if (existing != null) {
                return requireMatching(existing, deliveryKey);
            }
            throw persistenceFailure("回调交付唯一键冲突", duplicate);
        } catch (EnginePlatformException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw persistenceFailure("回调交付入队失败", failure);
        }
    }

    private static CallbackDeliveryEnvelope validate(
            CallbackDeliverySource source,
            WebhookRequestContext context,
            String callbackPath,
            CallbackPayload payload,
            Long execId) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(payload, "payload");
        if (execId == null || execId <= 0) {
            throw new IllegalArgumentException("execId must be positive");
        }
        if (!execId.equals(payload.getExecId())) {
            throw new IllegalArgumentException("callback payload execId does not match");
        }
        if (StringUtils.isBlank(payload.getTraceId())) {
            throw new IllegalArgumentException("callback payload traceId cannot be blank");
        }
        return new CallbackDeliveryEnvelope(context, callbackPath, payload);
    }

    private static YcCallbackDelivery requireMatching(
            YcCallbackDelivery existing,
            String deliveryKey) {
        if (!deliveryKey.equals(existing.getDeliveryKey())) {
            throw persistenceFailure("回调交付幂等记录不一致", null);
        }
        return existing;
    }

    private static String deliveryKey(String consumerCode, Long execId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String material = KEY_NAMESPACE + consumerCode + "\n"
                    + execId + "\n" + EVENT_TYPE.name();
            return HexFormat.of().formatHex(digest.digest(
                    material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static EnginePlatformException persistenceFailure(
            String message,
            Throwable cause) {
        return new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED,
                message,
                cause);
    }

    private void recordJob(CallbackDeliverySource source, String outcome) {
        if (operationalMetrics != null) {
            operationalMetrics.recordCallbackDeliveryJob(
                    source.name().toLowerCase(Locale.ROOT), outcome, 1);
        }
    }
}
