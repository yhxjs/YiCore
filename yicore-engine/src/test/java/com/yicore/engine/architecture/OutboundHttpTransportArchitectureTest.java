/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OutboundHttpTransportArchitectureTest {

    private static final String IMPLEMENTATION =
            "yicore-engine/src/main/java/com/yicore/engine/runtime/http/transport/"
                    + "OkHttpOutboundHttpTransport.java";
    private static final String INTERNAL_POLICY =
            "yicore-engine/src/main/java/com/yicore/engine/runtime/http/transport/"
                    + "HttpOutboundUrlPolicy.java";
    private static final String CALLBACK_POLICY =
            "yicore-engine/src/main/java/com/yicore/engine/interaction/callback/"
                    + "InteractionCallbackTargetPolicy.java";
    @Test
    void engineProductionCodeUsesOnlyTheUnifiedOutboundTransport() throws IOException {
        Path repository = findRepository();
        Path sourceRoot = repository.resolve("yicore-engine/src/main/java");
        List<String> violations = new ArrayList<>();
        int implementations = 0;

        try (var files = Files.walk(sourceRoot)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList()) {
                String relative = unix(repository.relativize(file));
                String source = Files.readString(file);
                if (source.contains("okhttp3.") && !Set.of(IMPLEMENTATION,
                        "yicore-engine/src/main/java/com/yicore/engine/runtime/http/transport/OutboundHttpPath.java").contains(relative)) {
                    violations.add(relative + ": direct OkHttp reference");
                }
                if (source.contains("HttpOutboundUrlPolicy")
                        && !Set.of(IMPLEMENTATION, INTERNAL_POLICY, CALLBACK_POLICY,
                        "yicore-engine/src/main/java/com/yicore/engine/runtime/action/ActionTriggerProcessor.java")
                        .contains(relative)) {
                    violations.add(relative + ": direct URL policy reference");
                }
                for (String token : List.of(
                        "java.net.http.",
                        "org.springframework.web.client.RestTemplate",
                        "java.net.HttpURLConnection")) {
                    if (source.contains(token)) {
                        violations.add(relative + ": forbidden token " + token);
                    }
                }
                if (source.contains("implements OutboundHttpTransport")) {
                    implementations++;
                }
            }
        }
        violations.sort(String::compareTo);

        assertEquals(List.of(), violations);
        assertEquals(1, implementations,
                "exactly one production OutboundHttpTransport implementation is required");
    }

    private static String unix(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static Path findRepository() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isDirectory(current.resolve("yicore-engine"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("YiCore repository root not found");
    }
}
