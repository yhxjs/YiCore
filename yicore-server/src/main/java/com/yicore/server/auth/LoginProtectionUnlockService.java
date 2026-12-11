/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import com.yicore.engine.util.PayloadSanitizeUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.stereotype.Service;

import java.util.Objects;

@Service
public final class LoginProtectionUnlockService {

    private static final Logger log = LoggerFactory.getLogger(LoginProtectionUnlockService.class);
    private static final int MAX_REASON_LENGTH = 256;
    private static final String STARTUP_OPERATOR = "local-operator";
    private static final String STARTUP_SOURCE = "local-process";

    private final AuthService authService;
    private final LoginAttemptLimiter limiter;
    private final LoginProtectionMetrics metrics;
    /** 与启动通道共用 yicore.security.allow-login-protection-unlock 开关；默认开启。 */
    private final boolean apiUnlockEnabled;

    public LoginProtectionUnlockService(
            AuthService authService,
            LoginAttemptLimiter limiter,
            LoginProtectionMetrics metrics,
            @org.springframework.beans.factory.annotation.Value(
                    "${yicore.security.allow-login-protection-unlock:false}") boolean apiUnlockEnabled) {
        this.authService = Objects.requireNonNull(authService, "authService");
        this.limiter = Objects.requireNonNull(limiter, "limiter");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.apiUnlockEnabled = apiUnlockEnabled;
    }

    public void unlockApi(String username, String sourceAddress, String reason) {
        unlock(
                LoginProtectionMetrics.UnlockChannel.API,
                username,
                username,
                sourceAddress,
                reason,
                apiUnlockEnabled);
    }

    public void unlockStartup(String username, String reason, boolean enabled) {
        unlock(
                LoginProtectionMetrics.UnlockChannel.STARTUP,
                STARTUP_OPERATOR,
                username,
                STARTUP_SOURCE,
                reason,
                enabled);
    }

    private void unlock(
            LoginProtectionMetrics.UnlockChannel channel,
            String operator,
            String target,
            String source,
            String reason,
            boolean enabled) {
        Reason normalizedReason = normalizeReason(reason);
        String normalizedTarget = target == null ? "" : target.trim();

        if (!enabled) {
            reject(channel, operator, normalizedTarget, source, normalizedReason.auditValue(),
                    "disabled", BizException.FORBIDDEN, "登录保护解锁未启用");
        }
        if (normalizedReason.failure() != null) {
            String message = "missing_reason".equals(normalizedReason.failure())
                    ? "解锁原因不能为空"
                    : "解锁原因不能超过 256 个字符";
            reject(channel, operator, normalizedTarget, source, normalizedReason.auditValue(),
                    normalizedReason.failure(), BizException.BAD_REQUEST, message);
        }

        final String storedTarget;
        try {
            storedTarget = authService.resolveActiveUsername(normalizedTarget);
        } catch (RuntimeException storageFailure) {
            rejectStoreFailure(
                    channel, operator, normalizedTarget, source, normalizedReason.auditValue());
            return;
        }
        if (storedTarget == null) {
            reject(channel, operator, normalizedTarget, source, normalizedReason.auditValue(),
                    "target_not_found", 404, "管理员不存在或已停用");
        }
        normalizedTarget = storedTarget;
        if (channel == LoginProtectionMetrics.UnlockChannel.API) {
            operator = storedTarget;
        }

        try {
            limiter.unlock(normalizedTarget);
        } catch (RuntimeException storageFailure) {
            rejectStoreFailure(
                    channel, operator, normalizedTarget, source, normalizedReason.auditValue());
            return;
        }
        audit(
                channel,
                LoginProtectionMetrics.UnlockOutcome.SUCCESS,
                operator,
                normalizedTarget,
                source,
                normalizedReason.auditValue(),
                null);
    }

    private void rejectStoreFailure(
            LoginProtectionMetrics.UnlockChannel channel,
            String operator,
            String target,
            String source,
            String reason) {
        reject(channel, operator, target, source, reason,
                "store_error", 500, "登录保护解锁失败");
    }

    private void reject(
            LoginProtectionMetrics.UnlockChannel channel,
            String operator,
            String target,
            String source,
            String reason,
            String failure,
            int code,
            String message) {
        audit(
                channel,
                LoginProtectionMetrics.UnlockOutcome.FAILURE,
                operator,
                target,
                source,
                reason,
                failure);
        throw new BizException(code, message);
    }

    private void audit(
            LoginProtectionMetrics.UnlockChannel channel,
            LoginProtectionMetrics.UnlockOutcome outcome,
            String operator,
            String target,
            String source,
            String reason,
            String failure) {
        metrics.unlock(channel, outcome);
        LoggingEventBuilder event = log.atWarn()
                .addKeyValue("event", "login_protection_unlock")
                .addKeyValue("channel", channel.tag())
                .addKeyValue("outcome", outcome.tag())
                .addKeyValue("operatorRef", LoginAttemptLimiter.accountReference(operator))
                .addKeyValue("targetRef", LoginAttemptLimiter.accountReference(target))
                .addKeyValue("sourceRef", LoginAttemptLimiter.reference(source))
                .addKeyValue("reason", PayloadSanitizeUtil.sanitizeAndTruncate(reason, 1024));
        if (failure != null) {
            event.addKeyValue("failure", failure);
        }
        event.log("Administrator login protection unlock");
    }

    private static Reason normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return new Reason("<missing>", "missing_reason");
        }
        StringBuilder cleaned = new StringBuilder(reason.length());
        boolean pendingSpace = false;
        for (int index = 0; index < reason.length(); ) {
            int codePoint = reason.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)
                    || Character.isSpaceChar(codePoint)
                    || Character.isISOControl(codePoint)) {
                pendingSpace = cleaned.length() > 0;
                continue;
            }
            if (pendingSpace) {
                cleaned.append(' ');
                pendingSpace = false;
            }
            cleaned.appendCodePoint(codePoint);
        }
        String value = cleaned.toString();
        if (value.isEmpty()) {
            return new Reason("<missing>", "missing_reason");
        }
        if (value.length() > MAX_REASON_LENGTH) {
            return new Reason("<invalid>", "invalid_reason");
        }
        return new Reason(value, null);
    }

    private record Reason(String auditValue, String failure) {
    }
}
