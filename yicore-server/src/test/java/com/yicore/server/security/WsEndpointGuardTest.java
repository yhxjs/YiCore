/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /ws 不在 JWT 过滤范围内；注册 WebSocket 端点前必须具备握手鉴权。
 */
class WsEndpointGuardTest {

    private static final List<String> WS_REGISTRATION_SIGNATURES = List.of(
            "@ServerEndpoint",
            "WebSocketConfigurer",
            "registerWebSocketHandlers",
            "TextWebSocketHandler",
            "BinaryWebSocketHandler",
            "WebSocketHandlerRegistry");

    @Test
    void noWebSocketEndpointIsRegisteredWithoutHandshakeAuthDesign() throws IOException {
        List<String> hits = new ArrayList<>();
        Path root = findRepository();
        for (String module : new String[] {"yicore-server", "yicore-engine"}) {
            Path main = root.resolve(module).resolve("src").resolve("main");
            if (!Files.isDirectory(main)) {
                continue;
            }
            try (Stream<Path> paths = Files.walk(main)) {
                paths.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                    String source = readSafely(path);
                    for (String signature : WS_REGISTRATION_SIGNATURES) {
                        if (source.contains(signature)) {
                            hits.add(module + ": " + path.getFileName() + " → " + signature);
                            break;
                        }
                    }
                });
            }
        }
        assertTrue(hits.isEmpty(),
                "检测到 WebSocket 端点注册，但 /ws 前缀无 JwtAuthFilter 覆盖且无握手鉴权设计；"
                        + "接入 WS 前必须实现 HandshakeInterceptor 会话校验，并建立与本测试配套的"
                        + "豁免面守护。命中：\n" + String.join("\n", hits));
    }

    private static String readSafely(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException failure) {
            return "";
        }
    }

    private static Path findRepository() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("docker-compose.yml"))
                    && Files.isRegularFile(current.resolve("yicore-server/pom.xml"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("YiCore repository root not found");
    }
}
