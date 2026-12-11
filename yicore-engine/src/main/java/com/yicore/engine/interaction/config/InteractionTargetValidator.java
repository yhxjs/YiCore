/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

public final class InteractionTargetValidator {

    private InteractionTargetValidator() {
    }

    public static String validatePath(String value) {
        if (value == null || value.isBlank()) {
            throw invalid("callbackPath 不能为空");
        }
        String path = value.trim();
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("\\")) {
            throw invalid("callbackPath 必须是安全的绝对 API 路径");
        }
        try {
            URI uri = URI.create(path);
            if (uri.isAbsolute() || uri.getRawAuthority() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw invalid("callbackPath 不能包含域名、查询串或片段");
            }
            String decoded = path;
            for (int index = 0; index < 4; index++) {
                String next = URLDecoder.decode(decoded.replace("+", "%2B"), StandardCharsets.UTF_8);
                if (next.equals(decoded)) {
                    break;
                }
                decoded = next;
            }
            if (decoded.contains("\\") || decoded.chars().anyMatch(Character::isISOControl)) {
                throw invalid("callbackPath 包含非法字符");
            }
            for (String segment : decoded.split("/", -1)) {
                if (".".equals(segment) || "..".equals(segment)) {
                    throw invalid("callbackPath 不能包含路径穿越");
                }
            }
            return path;
        } catch (EnginePlatformException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("callbackPath 格式非法", exception);
        }
    }

    private static EnginePlatformException invalid(String message) {
        return new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, message);
    }

    private static EnginePlatformException invalid(String message, Throwable cause) {
        return new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, message, cause);
    }
}
