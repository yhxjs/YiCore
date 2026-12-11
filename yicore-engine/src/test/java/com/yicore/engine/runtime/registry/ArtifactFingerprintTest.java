/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.common.exception.BizException;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.tools.ToolProvider;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.jar.Attributes;

import static org.junit.jupiter.api.Assertions.*;

class ArtifactFingerprintTest {
    @TempDir Path temporary;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void changingOnlyTheDelegateChangesTheArtifactIdentity(boolean packaged) throws Exception {
        String[] hashes = new String[2];
        byte[][] facadeBytes = new byte[2][];
        for (int version = 0; version < 2; version++) {
            Path root = Files.createDirectory(temporary.resolve("v" + version));
            Path source = Files.createDirectory(root.resolve("src"));
            Path classes = Files.createDirectory(root.resolve("classes"));
            Path facade = source.resolve("Facade.java"), delegate = source.resolve("Delegate.java");
            Files.writeString(facade, "package probe; public class Facade { public static int run() { return Delegate.run(); } }");
            Files.writeString(delegate, "package probe; public class Delegate { public static int run() { return " + version + "; } }");
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                    "-d", classes.toString(), facade.toString(), delegate.toString()));
            facadeBytes[version] = Files.readAllBytes(classes.resolve("probe/Facade.class"));
            Path location = classes;
            if (packaged) {
                location = root.resolve("plugin.jar");
                try (var jar = new JarOutputStream(Files.newOutputStream(location)); var files = Files.walk(classes)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        jar.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                        Files.copy(file, jar); jar.closeEntry();
                    }
                }
            }
            try (var loader = new URLClassLoader(new java.net.URL[]{location.toUri().toURL()}, null)) {
                Class<?> type = loader.loadClass("probe.Facade");
                assertEquals(version, type.getMethod("run").invoke(null));
                hashes[version] = ReleaseDependencies.fingerprint(type);
            }
        }
        assertArrayEquals(facadeBytes[0], facadeBytes[1]);
        assertNotEquals(hashes[0], hashes[1]);
    }

    @Test
    void runtimeIdentityChangesWithADependencyOrItsResolutionOrder() throws Exception {
        Path first = temporary.resolve("first.jar"), second = temporary.resolve("second.jar");
        writeJar(first, "first-dependency", null); writeJar(second, "second-dependency", null);
        String identity = ArtifactFingerprint.classpath(java.util.List.of(first, second));
        assertNotEquals(identity, ArtifactFingerprint.classpath(java.util.List.of(second, first)));
        writeJar(second, "patched-dependency", null);
        assertNotEquals(identity, ArtifactFingerprint.classpath(java.util.List.of(first, second)));
    }

    @Test
    void launcherManifestIncludesTransitiveDependenciesAndHandlesCycles() throws Exception {
        Path launcher = temporary.resolve("launcher.jar"), library = temporary.resolve("library.jar");
        writeJar(launcher, "launcher", "library.jar missing/");
        writeJar(library, "library-v1", "launcher.jar");
        String identity = ArtifactFingerprint.classpath(java.util.List.of(launcher));
        writeJar(library, "library-v2", "launcher.jar");
        assertNotEquals(identity, ArtifactFingerprint.classpath(java.util.List.of(launcher)));
        assertEquals(ArtifactFingerprint.classpath(java.util.List.of(launcher)),
                ArtifactFingerprint.classpath(java.util.List.of(launcher, library)));
    }

    private static void writeJar(Path file, String content, String classpath) throws Exception {
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (classpath != null) manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classpath);
        try (var archive = new JarOutputStream(Files.newOutputStream(file), manifest)) {
            archive.putNextEntry(new JarEntry("resource.txt"));
            archive.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            archive.closeEntry();
        }
    }

    @Test
    void workerChangesInvalidateTheRunningProcessAndRestartGetsANewIdentity() throws Exception {
        Path binary = temporary.resolve("worker.jar");
        Files.writeString(binary, "worker-build-one");
        var properties = new RuntimePlatformProperties(); properties.setWorkerJar(binary);
        var identity = new ScriptWorkerIdentity(properties);
        String before = identity.fingerprint();
        Files.writeString(binary, "different-worker-build-two");
        assertEquals(409, assertThrows(BizException.class, identity::fingerprint).getCode());
        assertNotEquals(before, new ScriptWorkerIdentity(properties).fingerprint());
    }

    @Test
    void scriptContainerRequiresAnImmutableImageDigest() {
        var properties = new RuntimePlatformProperties(); properties.setWorkerMode("CONTAINER");
        properties.setContainerImage("worker:latest");
        var identity = new ScriptWorkerIdentity(properties);
        assertThrows(BizException.class, identity::fingerprint);
        properties.setContainerImage("registry.example/worker@sha256:" + "a".repeat(64));
        assertEquals("a".repeat(64), identity.fingerprint());
    }
}
