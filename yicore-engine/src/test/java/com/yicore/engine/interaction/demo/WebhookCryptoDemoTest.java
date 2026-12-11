/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookCryptoDemoTest {

    private static final String TEMPLATE_RESOURCE =
            "/interaction-demo/java/src/main/java/demo/WebhookCryptoDemo.java";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InteractionCryptoService crypto = new InteractionCryptoService(objectMapper);

    @ParameterizedTest
    @EnumSource(InteractionCryptoSuite.class)
    void mainPrintsDecryptableWebhookRequest(InteractionCryptoSuite suite, @TempDir Path tempDir)
            throws Exception {
        URL templateResource = getClass().getResource(TEMPLATE_RESOURCE);
        assertThat(templateResource)
                .as("Java Webhook Demo 模板")
                .isNotNull();

        InteractionKeyPair consumerKeyPair = crypto.generateKeyPair(suite);
        InteractionKeyPair yicoreKeyPair = crypto.generateKeyPair(suite);
        String template = Files.readString(Path.of(templateResource.toURI()));
        String source = template
                .replace("__CONSUMER_CODE__", "settlement")
                .replace("__CRYPTO_SUITE__", suite.name())
                .replace("__YICORE_PUBLIC_KEY_BASE64__",
                        Base64.getEncoder().encodeToString(yicoreKeyPair.publicKey()));

        Path sourceFile = tempDir.resolve("src/demo/WebhookCryptoDemo.java");
        Files.createDirectories(sourceFile.getParent());
        Files.writeString(sourceFile, source, StandardCharsets.UTF_8);
        Path privateKeyFile = tempDir.resolve("consumer-private-key.pem");
        Files.writeString(
                privateKeyFile,
                InteractionPemCodec.privateKeyPem(consumerKeyPair.privateKey()),
                StandardCharsets.UTF_8);

        Path classesDirectory = compile(sourceFile, tempDir.resolve("classes"));
        String output = invokeMain(classesDirectory, privateKeyFile);

        assertThat(output).contains("X-YiCore-Consumer-Code: settlement");
        assertThat(output).contains("Content-Type: application/json");
        int jsonStart = output.indexOf('{');
        assertThat(jsonStart).isGreaterThanOrEqualTo(0);

        InteractionEnvelope envelope = objectMapper.readValue(
                output.substring(jsonStart), InteractionEnvelope.class);
        JsonNode businessData = crypto.decrypt(
                suite,
                "settlement",
                envelope,
                consumerKeyPair.publicKey(),
                yicoreKeyPair.privateKey(),
                JsonNode.class);

        assertThat(businessData.path("chainName").asText()).isEqualTo("replace-with-chain-name");
        assertThat(businessData.path("async").asBoolean()).isFalse();
        assertThat(businessData.path("idempotencyKey").asText()).startsWith("demo-");
    }

    private Path compile(Path sourceFile, Path classesDirectory) throws Exception {
        Files.createDirectories(classesDirectory);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("JDK Java 编译器").isNotNull();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
                diagnostics, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units =
                    fileManager.getJavaFileObjects(sourceFile.toFile());
            boolean compiled = compiler.getTask(
                            null,
                            fileManager,
                            diagnostics,
                            List.of(
                                    "--release", "21",
                                    "-classpath", System.getProperty("java.class.path"),
                                    "-d", classesDirectory.toString()),
                            null,
                            units)
                    .call();
            assertThat(compiled)
                    .withFailMessage("Demo 编译失败：%s", diagnostics.getDiagnostics())
                    .isTrue();
        }
        return classesDirectory;
    }

    private String invokeMain(Path classesDirectory, Path privateKeyFile) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        try (URLClassLoader classLoader = new URLClassLoader(
                new URL[]{classesDirectory.toUri().toURL()}, getClass().getClassLoader());
             PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            Class<?> demoClass = Class.forName("demo.WebhookCryptoDemo", true, classLoader);
            Method main = demoClass.getMethod("main", String[].class);
            System.setOut(capture);
            main.invoke(null, (Object) new String[]{privateKeyFile.toString()});
        } finally {
            System.setOut(originalOut);
        }
        return output.toString(StandardCharsets.UTF_8);
    }
}
