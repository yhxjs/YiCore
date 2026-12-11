/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.demo;

import com.yicore.engine.interaction.config.InteractionConsumerView;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

class InteractionDemoArchiveServiceTest {

    private final InteractionDemoArchiveService service = new InteractionDemoArchiveService();

    @ParameterizedTest
    @ValueSource(strings = {"java", "python", "node", "go"})
    void archiveContainsRunnableDemoWithoutServerPrivateMaterial(String language) throws Exception {
        InteractionConsumerView consumer = new InteractionConsumerView();
        consumer.setConsumerCode("settlement");
        consumer.setConsumerName("结算平台");
        consumer.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        String ownPublicKey = "-----BEGIN PUBLIC KEY-----\nYiCorePublicOnly\n-----END PUBLIC KEY-----";

        Map<String, String> entries = unzip(service.create(language, consumer, ownPublicKey));
        String archiveText = String.join("\n", entries.values());

        assertThat(entries.keySet()).anyMatch(name -> name.endsWith("README.md"));
        assertThat(entries.keySet()).anyMatch(name -> runnableEntry(language, name));
        assertThat(archiveText)
                .contains("settlement")
                .contains("RSA_AES")
                .contains("YiCorePublicOnly")
                .doesNotContain("__CONSUMER_CODE__")
                .doesNotContain("__CRYPTO_SUITE__")
                .doesNotContain("__YICORE_PUBLIC_KEY_BASE64__")
                .doesNotContain("YICORE_INTERACTION_MASTER_KEY")
                .doesNotContain("BEGIN PRIVATE KEY");
    }

    @org.junit.jupiter.api.Test
    void goArchiveIncludesDependencyChecksums() throws Exception {
        InteractionConsumerView consumer = new InteractionConsumerView();
        consumer.setConsumerCode("settlement");
        consumer.setCryptoSuite(InteractionCryptoSuite.SM2_SM4);
        String ownPublicKey = "-----BEGIN PUBLIC KEY-----\nYiCorePublicOnly\n-----END PUBLIC KEY-----";

        Map<String, String> entries = unzip(service.create("go", consumer, ownPublicKey));

        assertThat(entries.keySet()).anyMatch(name -> name.endsWith("go.sum"));
    }

    private static boolean runnableEntry(String language, String name) {
        return switch (language) {
            case "java" -> name.endsWith("WebhookCryptoDemo.java");
            case "python" -> name.endsWith("webhook_crypto_demo.py");
            case "node" -> name.endsWith("webhook-crypto-demo.js");
            case "go" -> name.endsWith("main.go");
            default -> false;
        };
    }

    private static Map<String, String> unzip(byte[] archive) throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                input.transferTo(output);
                entries.put(entry.getName(), output.toString(StandardCharsets.UTF_8));
            }
        }
        return entries;
    }
}
