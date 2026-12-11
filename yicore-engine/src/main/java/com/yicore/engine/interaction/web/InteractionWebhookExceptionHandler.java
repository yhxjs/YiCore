/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import com.yicore.common.web.R;
import com.yicore.common.web.TraceIdUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class InteractionWebhookExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(InteractionWebhookExceptionHandler.class);

    @ExceptionHandler(InteractionPayloadTooLargeException.class)
    public ResponseEntity<R<Void>> handlePayloadTooLarge() {
        return error(HttpStatus.PAYLOAD_TOO_LARGE, "请求体过大");
    }

    @ExceptionHandler(InteractionFormatException.class)
    public ResponseEntity<R<Void>> handleFormat() {
        return error(HttpStatus.BAD_REQUEST, "请求格式错误");
    }

    @ExceptionHandler(InteractionNonceConflictException.class)
    public ResponseEntity<R<Void>> handleNonceConflict() {
        // 签名有效但 nonce 已消费：与笼统认证失败区分，对接方据此生成新 nonce 重试，
        // 而不是排查签名/密钥配置（密钥轮换窗口的"原样重试"会落到这里）。
        return error(HttpStatus.UNAUTHORIZED, InteractionNonceConflictException.MESSAGE);
    }

    @ExceptionHandler(InteractionAuthenticationException.class)
    public ResponseEntity<R<Void>> handleAuthentication() {
        return error(HttpStatus.UNAUTHORIZED, "交互认证失败");
    }

    @ExceptionHandler(InteractionStorageException.class)
    public ResponseEntity<R<Void>> handleStorage(InteractionStorageException failure) {
        // 不记录异常消息或 Throwable，避免 JDBC 的 SQL、参数和凭证进入日志。
        log.error("Interaction storage unavailable traceId={} operation={} failureType={}",
                TraceIdUtil.getOrCreate(), failure.operation(), failure.getCause().getClass().getName());
        return error(HttpStatus.SERVICE_UNAVAILABLE, failure.getMessage());
    }

    @ExceptionHandler(InteractionResponseException.class)
    public ResponseEntity<R<Void>> handleResponse() {
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "交互响应失败");
    }

    private static ResponseEntity<R<Void>> error(HttpStatus status, String message) {
        R<Void> body = R.fail(status.value(), message);
        body.setTraceId(TraceIdUtil.getOrCreate());
        return ResponseEntity.status(status).body(body);
    }
}
