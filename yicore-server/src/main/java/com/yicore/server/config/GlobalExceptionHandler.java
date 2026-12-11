/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.common.exception.BizException;
import com.yicore.common.web.R;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionCryptoException;
import com.yicore.common.web.TraceIdUtil;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 只回报前若干个字段，避免超长响应。 */
    private static final int MAX_REPORTED_FIELDS = 3;

    @ExceptionHandler(BizException.class)
    public ResponseEntity<R<Void>> handleBiz(BizException e) {
        HttpStatus status = errorStatus(e.getCode());
        return classifiedError(status, e.getMessage(), Integer.toString(e.getCode()), e);
    }

    @ExceptionHandler(EnginePlatformException.class)
    public ResponseEntity<R<Void>> handleEngine(EnginePlatformException e) {
        HttpStatus status = switch (e.code()) {
            case INVALID_REQUEST, VALIDATION_FAILED -> HttpStatus.BAD_REQUEST;
            case RESOURCE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONCURRENT_MODIFICATION -> HttpStatus.CONFLICT;
            case EXECUTION_CAPACITY_EXCEEDED -> HttpStatus.TOO_MANY_REQUESTS;
            case REGISTRY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case PERSISTENCE_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return classifiedError(status, safeEngineMessage(e.code(), e.getMessage()), e.code().name(), e);
    }

    @ExceptionHandler(InteractionCryptoException.class)
    public ResponseEntity<R<Void>> handleInteractionCrypto(InteractionCryptoException e) {
        String message = e.getMessage();
        return error(
                HttpStatus.BAD_REQUEST,
                message == null || message.isBlank() ? "密钥参数非法" : message);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<R<Void>> handleFieldValidation(BindException e) {
        return error(HttpStatus.BAD_REQUEST, validationMessage(
                e.getBindingResult().getFieldErrors().stream()
                        .limit(MAX_REPORTED_FIELDS)
                        .map(field -> describe(field.getField(), field.getDefaultMessage()))));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<R<Void>> handleConstraintViolation(ConstraintViolationException e) {
        return error(HttpStatus.BAD_REQUEST, validationMessage(
                e.getConstraintViolations().stream()
                        .limit(MAX_REPORTED_FIELDS)
                        .map(violation -> describe(
                                violation.getPropertyPath().toString(), violation.getMessage()))));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<R<Void>> handleUnreadableBody(HttpMessageNotReadableException e) {
        return error(HttpStatus.BAD_REQUEST, "请求体无法解析，请检查 JSON 格式与字符编码");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<R<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return error(HttpStatus.BAD_REQUEST, "请求参数类型不合法");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleOther(Exception e) {
        if (e instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
            HttpStatus status = HttpStatus.resolve(response.getStatusCode().value());
            String message = status == null ? "请求无法处理" : status.getReasonPhrase();
            ResponseEntity<R<Void>> result = error(response.getStatusCode(), message);
            return ResponseEntity.status(response.getStatusCode())
                    .headers(response.getHeaders()).body(result.getBody());
        }
        return classifiedError(HttpStatus.INTERNAL_SERVER_ERROR, "操作失败", "UNHANDLED", e);
    }

    private static ResponseEntity<R<Void>> classifiedError(
            HttpStatus status, String message, String code, Throwable failure) {
        String traceId = TraceIdUtil.getOrCreate();
        if (status.is5xxServerError()) {
            logInternalFailure(traceId, code, failure);
        }
        return error(status, message, traceId);
    }

    /** JDBC 异常消息可能含 SQL、参数和凭证，仅记录类型、栈位置及规范的 SQL 诊断码。 */
    private static void logInternalFailure(String traceId, String code, Throwable failure) {
        Throwable root = failure;
        SQLException sql = null;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = failure; current != null && seen.size() < 32 && seen.add(current);
                current = current.getCause()) {
            root = current;
            if (current instanceof SQLException sqlFailure) {
                sql = sqlFailure;
            }
        }
        String frames = Arrays.stream(root.getStackTrace()).limit(12)
                .map(StackTraceElement::toString).collect(Collectors.joining(" <- "));
        String sqlState = sql == null ? null : sql.getSQLState();
        if (sqlState != null && !sqlState.matches("[A-Za-z0-9]{5}")) {
            sqlState = "<invalid>";
        }
        // 不传 Throwable 参数，避免日志框架再次输出未脱敏的异常消息或 cause 链。
        log.error("internal error, traceId={}, code={}, failureType={}, rootType={}, rootFrames={}, sqlState={}, sqlErrorCode={}",
                traceId, code, failure.getClass().getName(), root.getClass().getName(), frames,
                sqlState, sql == null ? null : sql.getErrorCode());
    }

    /**
     * 只拼接字段名与注解上自带的提示文案，绝不回显被拒绝的原始值，
     * 以免调用方内容（含换行）进入响应与日志。
     */
    private static String validationMessage(Stream<String> details) {
        String detail = details.collect(Collectors.joining("；"));
        return detail.isEmpty() ? "请求参数校验失败" : "请求参数校验失败：" + detail;
    }

    private static String describe(String field, String message) {
        String reason = message == null || message.isBlank() ? "不合法" : message;
        return reason.startsWith(field) ? reason : field + " " + reason;
    }

    private static HttpStatus errorStatus(int code) {
        HttpStatus status = HttpStatus.resolve(code);
        return status != null && status.isError() ? status : HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private static String safeEngineMessage(EngineErrorCode code, String message) {
        if (code == EngineErrorCode.PERSISTENCE_FAILED) {
            return "数据操作失败";
        }
        return message == null || message.isBlank() ? "操作失败" : message;
    }

    private static ResponseEntity<R<Void>> error(HttpStatusCode status, String message) {
        return error(status, message, TraceIdUtil.getOrCreate());
    }

    private static ResponseEntity<R<Void>> error(
            HttpStatusCode status, String message, String traceId) {
        R<Void> body = R.fail(status.value(), message);
        body.setTraceId(traceId);
        return ResponseEntity.status(status).body(body);
    }
}
