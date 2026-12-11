/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.demo;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.config.InteractionConsumerView;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
public class InteractionDemoArchiveService {

    private static final Map<String, List<String>> LANGUAGE_FILES = Map.of(
            "java", List.of(
                    "README.md",
                    "pom.xml",
                    "src/main/java/demo/WebhookCryptoDemo.java"),
            "python", List.of(
                    "README.md",
                    "requirements.txt",
                    "webhook_crypto_demo.py"),
            "node", List.of(
                    "README.md",
                    "package.json",
                    "webhook-crypto-demo.js"),
            "go", List.of(
                    "README.md",
                    "go.mod",
                    "go.sum",
                    "main.go"));

    public byte[] create(
            String language,
            InteractionConsumerView consumer,
            String ownPublicKeyPem) {
        List<String> files = LANGUAGE_FILES.get(language);
        if (files == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "Demo language 仅支持 java、python、node 或 go");
        }
        if (consumer == null || consumer.getCryptoSuite() == null
                || consumer.getConsumerCode() == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "使用方配置信息不完整");
        }
        String ownPublicKeyBase64 = Base64.getEncoder().encodeToString(
                InteractionPemCodec.decode(ownPublicKeyPem));
        String root = "yicore-webhook-" + language + "-demo/";

        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            for (String relativePath : files) {
                String resourcePath = "interaction-demo/" + language + "/" + relativePath;
                ClassPathResource resource = new ClassPathResource(resourcePath);
                if (!resource.exists()) {
                    throw new IllegalStateException("Demo resource missing: " + resourcePath);
                }
                String content = new String(
                        resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                        .replace("__CONSUMER_CODE__", consumer.getConsumerCode())
                        .replace("__CRYPTO_SUITE__", consumer.getCryptoSuite().name())
                        .replace("__YICORE_PUBLIC_KEY_BASE64__", ownPublicKeyBase64);
                zip.putNextEntry(new ZipEntry(root + relativePath.replace('\\', '/')));
                zip.write(content.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.finish();
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("交互 Demo 打包失败", exception);
        }
    }
}
