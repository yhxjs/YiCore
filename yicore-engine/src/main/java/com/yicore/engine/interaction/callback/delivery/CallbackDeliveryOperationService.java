/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.domain.vo.YcCallbackDeliveryVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.util.PayloadSanitizeUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

@Service
public class CallbackDeliveryOperationService {

    private static final int ERROR_MAX_BYTES = 1000;

    private final YcCallbackDeliveryMapper mapper;
    private final ExecutionProperties properties;
    private final Clock clock;
    private final ResourceAccessService resourceAccess;
    private final CallbackDeliveryStateMachine stateMachine =
            new CallbackDeliveryStateMachine();
    private OperationalMetrics operationalMetrics;

    @Autowired
    public CallbackDeliveryOperationService(
            YcCallbackDeliveryMapper mapper,
            ExecutionProperties properties, ResourceAccessService resourceAccess) {
        this(mapper, properties, Clock.systemUTC(), resourceAccess);
    }

    public CallbackDeliveryOperationService(
            YcCallbackDeliveryMapper mapper,
            ExecutionProperties properties,
            Clock clock, ResourceAccessService resourceAccess) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.resourceAccess = Objects.requireNonNull(resourceAccess, "resourceAccess");
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    public YcCallbackDeliveryVO queryByExecution(Long execId) {
        requirePositive(execId, "execId");
        resourceAccess.requireExecution(execId, "job:read");
        YcCallbackDelivery delivery = mapper.selectByExecution(
                execId, CallbackDeliveryEventType.CHAIN_FINISHED.name());
        if (delivery == null) {
            throw notFound("回调交付记录不存在: " + execId);
        }
        return toView(delivery);
    }

    @Transactional(rollbackFor = Exception.class)
    public YcCallbackDeliveryVO redrive(Long deliveryId) {
        requirePositive(deliveryId, "deliveryId");
        YcCallbackDelivery delivery = mapper.selectByDeliveryId(deliveryId);
        if (delivery == null) {
            throw notFound("回调交付记录不存在: " + deliveryId);
        }
        resourceAccess.requireExecution(delivery.getExecId(), "job:manage");
        CallbackDeliveryStatus current = CallbackDeliveryStatus.valueOf(
                delivery.getStatus());
        if (current != CallbackDeliveryStatus.DEAD_LETTER) {
            throw conflict("仅死信回调交付可以重新排队");
        }
        stateMachine.require(current, CallbackDeliveryStatus.PENDING);

        Instant now = clock.instant();
        int maxAttempts = Math.max(1, properties.getCallback().getMaxAttempts());
        if (mapper.redriveDeadLetter(deliveryId, maxAttempts, now) != 1) {
            throw conflict("回调交付状态已变化，请刷新后重试");
        }
        delivery.setStatus(CallbackDeliveryStatus.PENDING.name());
        delivery.setAttemptCount(0);
        delivery.setMaxAttempts(maxAttempts);
        delivery.setNextAttemptAt(now);
        delivery.setLeaseOwner(null);
        delivery.setLeaseUntil(null);
        delivery.setLastHttpStatus(null);
        delivery.setLastErrorCode(null);
        delivery.setLastErrorMessage(null);
        delivery.setFirstAttemptAt(null);
        delivery.setCompletedAt(null);
        delivery.setDeadLetteredAt(null);
        delivery.setUpdateTime(now);
        recordJob(delivery, "redriven");
        return toView(delivery);
    }

    private static YcCallbackDeliveryVO toView(YcCallbackDelivery delivery) {
        return new YcCallbackDeliveryVO(
                stringValue(delivery.getDeliveryId()),
                stringValue(delivery.getExecId()),
                delivery.getTraceId(),
                delivery.getSource(),
                delivery.getEventType(),
                delivery.getStatus(),
                value(delivery.getAttemptCount()),
                value(delivery.getMaxAttempts()),
                delivery.getNextAttemptAt(),
                delivery.getLastHttpStatus(),
                delivery.getLastErrorCode(),
                PayloadSanitizeUtil.sanitizeAndTruncate(
                        delivery.getLastErrorMessage(), ERROR_MAX_BYTES),
                CallbackDeliveryStatus.DEAD_LETTER.name().equals(delivery.getStatus()),
                delivery.getFirstAttemptAt(),
                delivery.getCompletedAt(),
                delivery.getDeadLetteredAt(),
                delivery.getCreateTime(),
                delivery.getUpdateTime());
    }

    private static String stringValue(Long value) {
        return value != null ? String.valueOf(value) : null;
    }

    private static int value(Integer value) {
        return value != null ? value : 0;
    }

    private static void requirePositive(Long value, String name) {
        if (value == null || value <= 0) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, name + " 必须为正整数");
        }
    }

    private static EnginePlatformException notFound(String message) {
        return new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private static EnginePlatformException conflict(String message) {
        return new EnginePlatformException(
                EngineErrorCode.CONCURRENT_MODIFICATION, message);
    }

    private void recordJob(YcCallbackDelivery delivery, String outcome) {
        if (operationalMetrics != null) {
            String source = delivery.getSource() != null
                    ? delivery.getSource().toLowerCase(Locale.ROOT)
                    : "unknown";
            operationalMetrics.recordCallbackDeliveryJob(source, outcome, 1);
        }
    }
}
