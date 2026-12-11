/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.architecture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectIndependenceTest {

    private static final Pattern EXTERNAL_PRODUCT = Pattern.compile(
            "(?i)" + "lite" + "flow|com\\." + "yomahub");
    private static final Pattern OBSOLETE_IDENTIFIER = Pattern.compile(
            "\\b(?:L" + "f|l" + "f)[A-Z][A-Za-z0-9_]*");
    private static final Pattern OBSOLETE_NAMESPACE = Pattern.compile(
            "(?i)\\b" + "l" + "f[:_][a-z0-9:_-]+");

    private static final List<String> SOURCE_ROOTS = List.of(
            "yicore-common/src",
            "yicore-runtime/src",
            "yicore-script-api/src",
            "yicore-script-host/src",
            "yicore-script-worker/src",
            "yicore-api/src",
            "yicore-engine/src",
            "yicore-job-xxl/src",
            "yicore-server/src",
            "yicore-action-archetype/src",
            "yicore-ui/src",
            "yicore-ui/tests",
            "sql",
            "docker",
            "examples",
            "docs",
            ".github");

    private static final List<String> ROOT_FILES = List.of(
            ".editorconfig",
            ".gitattributes",
            ".gitignore",
            "LICENSE",
            "pom.xml",
            ".flattened-pom.xml",
            "docker-compose.yml",
            ".env.example",
            "README.md",
            "README_EN.md",
            "CONTRIBUTING.md",
            "CONTRIBUTING_EN.md",
            "CHANGELOG.md",
            "PRODUCT.md",
            "SECURITY.md",
            "CODE_OF_CONDUCT.md",
            "SUPPORT.md",
            "yicore-ui/package.json",
            "yicore-ui/package-lock.json",
            "yicore-ui/.env.development",
            "yicore-ui/tsconfig.json",
            "yicore-ui/vite.config.ts",
            "yicore-ui/vitest.config.ts",
            "yicore-ui/playwright.config.ts",
            "yicore-ui/index.html");

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".java", ".xml", ".yml", ".yaml", ".properties",
            ".ts", ".vue", ".js", ".json", ".md", ".sql",
            ".txt", ".toml", ".sh", ".ps1", ".html");

    private static final Set<String> TEXT_FILE_NAMES = Set.of(
            "LICENSE", ".editorconfig", ".gitattributes", ".gitignore",
            ".env.example", ".env.development");

    @Test
    void firstPartyFilesUseFinalProjectIdentity() throws IOException {
        Path repository = repositoryRoot();
        List<String> violations = new ArrayList<>();

        for (Path file : projectFiles(repository)) {
            String relative = relative(repository, file);
            String fileName = file.getFileName().toString();
            if (forbiddenFileName(fileName)) {
                violations.add(relative + ": forbidden file name");
            }
            if (!isTextFile(file)) {
                continue;
            }

            List<String> lines = Files.readAllLines(file);
            for (int index = 0; index < lines.size(); index++) {
                String line = lines.get(index);
                if (forbiddenText(line)) {
                    violations.add(relative + ":" + (index + 1) + ":" + line.trim());
                }
            }
        }

        assertTrue(violations.isEmpty(), () -> failureMessage(violations));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "uses: actions/setup-java@d7793b545071e98d581d3bf084a51c3213318a07",
            "FROM example/image@sha256:d1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcde",
            "Task 1", "M1", "color: #abcdef", "<path d=\"M13 15 L6 3\" />"
    })
    void acceptsProjectTextWithoutObsoleteIdentity(String text) {
        assertFalse(forbiddenText(text));
    }

    @Test
    void actualObsoleteProductIdentityRemainsForbidden() {
        assertTrue(forbiddenText("lite" + "flow"));
        assertTrue(forbiddenText("com." + "yomahub.example"));
    }

    private static List<Path> projectFiles(Path repository) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String root : SOURCE_ROOTS) {
            Path path = repository.resolve(root);
            if (!Files.exists(path)) {
                continue;
            }
            try (var paths = Files.walk(path)) {
                paths.filter(Files::isRegularFile)
                        .filter(candidate -> !excluded(repository, candidate))
                        .forEach(files::add);
            }
        }
        ROOT_FILES.stream()
                .map(repository::resolve)
                .filter(Files::isRegularFile)
                .forEach(files::add);
        try (var paths = Files.walk(repository)) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().equals("pom.xml")
                            || path.getFileName().toString().equals(".flattened-pom.xml"))
                    .filter(path -> !excluded(repository, path))
                    .forEach(files::add);
        }
        return files.stream().distinct().sorted().toList();
    }

    private static boolean forbiddenFileName(String fileName) {
        return EXTERNAL_PRODUCT.matcher(fileName).find()
                || OBSOLETE_IDENTIFIER.matcher(fileName).find();
    }

    private static boolean forbiddenText(String line) {
        return EXTERNAL_PRODUCT.matcher(line).find()
                || OBSOLETE_IDENTIFIER.matcher(line).find()
                || OBSOLETE_NAMESPACE.matcher(line).find();
    }

    private static boolean isTextFile(Path path) {
        String name = path.getFileName().toString();
        return TEXT_EXTENSIONS.stream().anyMatch(name::endsWith)
                || TEXT_FILE_NAMES.contains(name)
                || name.equals("Dockerfile")
                || name.startsWith("Dockerfile.");
    }

    private static boolean excluded(Path repository, Path path) {
        String relative = relative(repository, path);
        return relative.startsWith(".git/")
                || relative.contains("/node_modules/")
                || relative.contains("/target/")
                || relative.contains("/dist/")
                || relative.contains("/test-results/");
    }

    private static String failureMessage(List<String> violations) {
        int shown = Math.min(violations.size(), 200);
        String suffix = violations.size() > shown
                ? "\n... " + (violations.size() - shown) + " more violation(s)"
                : "";
        return "Project independence violations (" + violations.size() + "):\n"
                + String.join("\n", violations.subList(0, shown))
                + suffix;
    }

    private static Path repositoryRoot() {
        Path base = Path.of(System.getProperty("basedir", "."))
                .toAbsolutePath()
                .normalize();
        return base.endsWith("yicore-engine") ? base.getParent() : base;
    }

    private static String relative(Path repository, Path path) {
        return repository.relativize(path.toAbsolutePath().normalize())
                .toString()
                .replace('\\', '/');
    }
}
