/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.http.HttpResponseStatusPolicy;
import com.yicore.engine.runtime.http.transport.OutboundHttpTargetRejectedException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/**
 * HTTP 数据源：调用 REST 接口取数据。
 *
 * <p>ds_config：{"url":"...","method":"GET|POST","headers":{...},"body":"..."}。
 * body/url 支持 ${param} 占位符（用 params 替换）。responseType 默认 json，
 * 必须是完整合法 JSON；显式 text 模式返回原始文本。</p>
 *
 */
@Component
@RequiredArgsConstructor
public class HttpDataSourceHandler {

    private static final int TIMEOUT_MS = 10000;

    private final ObjectMapper objectMapper;
    private final OutboundHttpTransport transport;

    @SuppressWarnings("unchecked")
    public Object fetch(String dsConfig, Map<String, Object> params, long timeoutMillis) {
        if (timeoutMillis <= 0) {
            throw failure(ComponentFailureKind.EXECUTION, false,
                    new TimeoutException("HTTP data source execution budget exhausted"));
        }
        if (StringUtils.isBlank(dsConfig)) {
            throw failure(ComponentFailureKind.CONFIGURATION, false, null);
        }
        OutboundHttpTransport.Request request;
        String responseType;
        try {
            Map<String, Object> cfg = objectMapper.readValue(dsConfig, Map.class);
            Object configuredType = cfg.getOrDefault("responseType", "json");
            if (!(configuredType instanceof String type)
                    || !Set.of("json", "text").contains(type)) {
                throw failure(ComponentFailureKind.CONFIGURATION, false, null);
            }
            responseType = type;
            Object urlValue = cfg.get("url");
            if (!(urlValue instanceof String urlTemplate)) {
                throw failure(ComponentFailureKind.CONFIGURATION, false, null);
            }
            String url = replacePlaceholders(urlTemplate, params);
            if (StringUtils.isBlank(url)) {
                throw failure(ComponentFailureKind.CONFIGURATION, false, null);
            }
            String method = StringUtils.defaultIfBlank((String) cfg.get("method"), "GET")
                    .toUpperCase(Locale.ROOT);
            if (!Set.of("GET", "POST", "PUT", "DELETE").contains(method)) {
                throw failure(ComponentFailureKind.CONFIGURATION, false, null);
            }
            Map<String, String> requestHeaders = new LinkedHashMap<>();
            Object headers = cfg.get("headers");
            if (headers instanceof Map) {
                ((Map<String, Object>) headers).forEach(
                        (key, value) -> requestHeaders.put(key, String.valueOf(value)));
            } else if (headers != null) {
                throw failure(ComponentFailureKind.CONFIGURATION, false, null);
            }
            String requestBody = null;
            Object body = cfg.get("body");
            if (body != null && !"GET".equals(method)) {
                requestBody = body instanceof String
                        ? replacePlaceholders((String) body, params)
                        : objectMapper.writeValueAsString(body);
            }
            int requestTimeoutMs = (int) Math.min(TIMEOUT_MS, timeoutMillis);
            request = new OutboundHttpTransport.Request(
                    OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                    urlTemplate,
                    url,
                    method,
                    requestHeaders,
                    requestBody,
                    requestTimeoutMs,
                    requestTimeoutMs,
                    OutboundHttpTransport.ResponseMode.BOUNDED_BODY);
        } catch (ComponentProcessingFailure failure) {
            throw failure;
        } catch (Exception failure) {
            throw failure(ComponentFailureKind.CONFIGURATION, false, failure);
        }

        OutboundHttpTransport.Response response;
        try {
            response = transport.execute(request);
        } catch (OutboundHttpTargetRejectedException failure) {
            throw failure(ComponentFailureKind.CONFIGURATION, false, failure);
        } catch (Exception failure) {
            throw failure(ComponentFailureKind.TRANSPORT, isNetworkFailure(failure), failure);
        }
        response = HttpResponseStatusPolicy.requireSuccessful(response);
        String responseBody = response.body();
        if ("text".equals(responseType)) {
            return responseBody;
        }
        if (StringUtils.isBlank(responseBody)) {
            return null;
        }
        try {
            return objectMapper.readerFor(Object.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(responseBody);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw failure(ComponentFailureKind.EXECUTION, false, failure);
        } catch (IllegalArgumentException failure) {
            throw failure(ComponentFailureKind.EXECUTION, false, failure);
        }
    }

    private String replacePlaceholders(String template, Map<String, Object> params) {
        if (template == null) {
            return template;
        }
        String result = template;
        if (params != null) {
            for (Map.Entry<String, Object> entry : params.entrySet()) {
                result = result.replace(
                        "${" + entry.getKey() + "}", String.valueOf(entry.getValue()));
            }
        }
        if (result.contains("${")) {
            throw failure(ComponentFailureKind.CONFIGURATION, false, null);
        }
        return result;
    }

    private static boolean isNetworkFailure(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure;
             cause != null && visited.add(cause);
             cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private static ComponentProcessingFailure failure(
            ComponentFailureKind kind,
            boolean retryable,
            Throwable cause
    ) {
        return new ComponentProcessingFailure(kind, retryable, cause);
    }
}
