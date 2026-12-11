/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http;

import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import com.yicore.engine.util.PayloadSanitizeUtil;

/** Shared success and retry classification for outbound HTTP responses. */
public final class HttpResponseStatusPolicy {
    private static final int ERROR_SUMMARY_MAX_BYTES = 1_024;

    private HttpResponseStatusPolicy() {
    }

    public static OutboundHttpTransport.Response requireSuccessful(
            OutboundHttpTransport.Response response) {
        if (response == null) {
            throw failure(false, "HTTP transport returned no response");
        }
        int status = response.status();
        if (status >= 200 && status < 300) {
            return response;
        }
        boolean retryable = status == 408
                || status == 429
                || status >= 500 && status < 600;
        String prefix = "HTTP " + status + " response: ";
        // 在添加说明前处理响应体，使 JSON 键名能被解析并递归脱敏。
        String summary = prefix + PayloadSanitizeUtil.sanitizeAndTruncate(
                value(response.body()), ERROR_SUMMARY_MAX_BYTES - prefix.length());
        throw failure(retryable, summary);
    }

    private static String value(String body) {
        return body == null || body.isBlank() ? "<empty>" : body;
    }

    private static ComponentProcessingFailure failure(boolean retryable, String message) {
        return new ComponentProcessingFailure(
                ComponentFailureKind.EXECUTION,
                retryable,
                new IllegalStateException(message));
    }
}
