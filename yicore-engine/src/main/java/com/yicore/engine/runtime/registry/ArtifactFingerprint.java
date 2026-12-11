/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

/** Hashes all files in the defining artifact, including delegated implementations and resources. */
final class ArtifactFingerprint {
    private static final ConcurrentHashMap<String, String> HASHES = new ConcurrentHashMap<>();
    private ArtifactFingerprint() { }

    static String runtime() { return RunningBuild.HASH; }

    private static final class RunningBuild {
        private static final String HASH = classpath(java.util.Arrays.stream(
                System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(java.io.File.pathSeparator), -1))
                .map(Path::of).toList());
    }

    /** Includes the executable Boot jar (and nested libraries) or the complete development classpath. */
    static String classpath(java.util.List<Path> entries) {
        var digest = digest();
        digest.update((System.getProperty("java.vendor") + ":" + Runtime.version()).getBytes(StandardCharsets.UTF_8));
        try {
            Set<Path> visited = new HashSet<>();
            for (Path entry : entries) {
                addClasspath(digest, entry, visited);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException failure) { throw new IllegalStateException("Runtime build identity unavailable", failure); }
    }

    private static void addClasspath(MessageDigest digest, Path entry, Set<Path> visited) throws IOException {
        Path root = entry.toAbsolutePath().normalize();
        // The JVM ignores absent entries. Keep their place in the identity without requiring unused directories.
        if (!Files.exists(root)) { digest.update((byte) 0); return; }
        root = root.toRealPath();
        if (!visited.add(root)) return;
        if (Files.isDirectory(root)) {
            digest.update((byte) 1);
            Path directory = root;
            try (var files = Files.walk(directory)) {
                for (Path file : files.filter(Files::isRegularFile)
                        .sorted(Comparator.comparing(path -> directory.relativize(path).toString().replace('\\', '/'))).toList()) {
                    add(digest, directory.relativize(file).toString().replace('\\', '/'), Files.newInputStream(file));
                }
            }
        } else {
            digest.update((byte) 2);
            digest.update(HexFormat.of().parseHex(file(root)));
            // Launcher jars (including Surefire) can declare the actual libraries in Class-Path.
            try (var archive = new JarFile(root.toFile())) {
                var manifest = archive.getManifest();
                String references = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                if (references != null && !references.isBlank()) {
                    for (String reference : references.trim().split("\\s+")) {
                        var location = root.toUri().resolve(reference);
                        if (!"file".equalsIgnoreCase(location.getScheme()))
                            throw new IllegalStateException("Runtime dependencies must be local immutable artifacts");
                        addClasspath(digest, Path.of(location), visited);
                    }
                }
            }
        }
        digest.update((byte) 0);
    }

    static String of(Class<?> type) {
        var resource = type.getResource("/" + type.getName().replace('.', '/') + ".class");
        if (resource == null) throw new IllegalStateException("Execution artifact identity unavailable");
        try {
            var connection = resource.openConnection();
            if (connection instanceof JarURLConnection jar) {
                String key = jar.getJarFileURL().toExternalForm();
                return HASHES.computeIfAbsent(key, ignored -> {
                    jar.setUseCaches(false);
                    try (var archive = jar.getJarFile()) {
                        var digest = digest();
                        for (var entry : archive.stream().filter(e -> !e.isDirectory())
                                .sorted(Comparator.comparing(java.util.jar.JarEntry::getName)).toList()) {
                            add(digest, entry.getName(), archive.getInputStream(entry));
                        }
                        return HexFormat.of().formatHex(digest.digest());
                    } catch (IOException failure) { throw new IllegalStateException("Execution artifact identity unavailable", failure); }
                });
            }
            if (!"file".equals(resource.getProtocol())) throw new IllegalStateException("Unsupported execution artifact location");
            Path root = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
            return HASHES.computeIfAbsent(root.toUri().toString(), ignored -> {
                var digest = digest();
                try (var files = Files.walk(root)) {
                    for (Path file : files.filter(Files::isRegularFile)
                            .sorted(Comparator.comparing(path -> root.relativize(path).toString().replace('\\', '/'))).toList()) {
                        add(digest, root.relativize(file).toString().replace('\\', '/'), Files.newInputStream(file));
                    }
                    return HexFormat.of().formatHex(digest.digest());
                } catch (IOException failure) { throw new IllegalStateException("Execution artifact identity unavailable", failure); }
            });
        } catch (java.net.URISyntaxException | IOException failure) {
            throw new IllegalStateException("Execution artifact identity unavailable", failure);
        }
    }

    static String file(Path file) throws IOException {
        var digest = digest();
        try (var input = new DigestInputStream(Files.newInputStream(file), digest)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void add(MessageDigest digest, String name, InputStream input) throws IOException {
        digest.update(name.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        var content = digest();
        try (var stream = new DigestInputStream(input, content)) {
            stream.transferTo(java.io.OutputStream.nullOutputStream());
        }
        digest.update(content.digest());
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
