/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeploymentSecurityConfigurationTest {

    private static final String SERVER_TMPFS =
            "/tmp/yicore:rw,size=256m,uid=10001,gid=10001,mode=0700";
    private static final String UI_CACHE_TMPFS =
            "/var/cache/nginx:rw,size=16m,uid=101,gid=101,mode=0700";
    private static final String UI_RUN_TMPFS =
            "/var/run:rw,size=1m,uid=101,gid=101,mode=0700";
    private static final String MYSQL_IMAGE =
            "mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b";
    private static final String DEFAULT_CORS_ORIGINS =
            "http://localhost:8521,http://127.0.0.1:8521,"
                    + "http://localhost:4173,http://127.0.0.1:4173";

    private final Path repository = findRepository();

    @Test
    void serverAndProcessWorkerRunAsFixedNonRootUser() throws IOException {
        String dockerfile = Files.readString(repository.resolve("docker/server/Dockerfile"));

        assertTrue(dockerfile.contains("groupadd --gid 10001 yicore"));
        assertTrue(dockerfile.contains("useradd --uid 10001 --gid 10001"));
        assertTrue(dockerfile.contains("mkdir -p /tmp/yicore"));
        assertTrue(dockerfile.contains("chown 10001:10001 /tmp/yicore"));
        assertTrue(dockerfile.contains("chmod 0700 /tmp/yicore"));
        assertTrue(dockerfile.contains(
                "chmod 0444 /app/app.jar /app/script-worker.jar"));
        assertTrue(dockerfile.contains(
                "JAVA_TOOL_OPTIONS=\"-Djava.io.tmpdir=/tmp/yicore\""));
        assertTrue(dockerfile.contains("USER 10001:10001"));
    }

    @Test
    void composeMakesOnlyServerRuntimeTempDirectoryWritable() throws IOException {
        Map<String, Object> compose = yaml(repository.resolve("docker-compose.yml"));
        Map<String, Object> services = map(compose.get("services"));
        Map<String, Object> server = map(services.get("yicore-server"));

        assertEquals(Boolean.TRUE, server.get("read_only"));
        assertEquals(List.of(SERVER_TMPFS), server.get("tmpfs"));
    }

    @Test
    void uiRunsAsNonRootWithReadOnlyFilesystemAndNoCapabilities() throws IOException {
        String dockerfile = Files.readString(repository.resolve("docker/ui/Dockerfile"));
        String nginx = Files.readString(repository.resolve("docker/ui/nginx.conf"));
        Map<String, Object> compose = yaml(repository.resolve("docker-compose.yml"));
        Map<String, Object> services = map(compose.get("services"));
        Map<String, Object> ui = map(services.get("yicore-ui"));

        assertTrue(dockerfile.contains("USER 101:101"));
        assertTrue(dockerfile.contains("EXPOSE 8080"));
        assertTrue(nginx.contains("listen 8080;"));
        assertEquals(Boolean.TRUE, ui.get("read_only"));
        assertEquals(List.of(UI_CACHE_TMPFS, UI_RUN_TMPFS), ui.get("tmpfs"));
        assertEquals(List.of("ALL"), ui.get("cap_drop"));
        assertEquals(List.of("no-new-privileges:true"), ui.get("security_opt"));
        assertEquals(List.of("127.0.0.1:${YICORE_UI_PORT:-8521}:8080"), ui.get("ports"));
        Map<String, Object> healthcheck = map(ui.get("healthcheck"));
        assertEquals(
                List.of("CMD", "wget", "--quiet", "--spider",
                        "http://127.0.0.1:8080/"),
                healthcheck.get("test"));
    }

    @Test
    void composeRequiresDedicatedCredentialsAndBindsDataPortsToLoopback()
            throws IOException {
        Map<String, Object> compose = yaml(repository.resolve("docker-compose.yml"));
        Map<String, Object> services = map(compose.get("services"));
        Map<String, Object> mysql = map(services.get("mysql"));
        Map<String, Object> redis = map(services.get("redis"));
        Map<String, Object> server = map(services.get("yicore-server"));

        assertEquals(
                List.of("127.0.0.1:${YICORE_MYSQL_PORT:-3306}:3306"),
                mysql.get("ports"));
        Map<String, Object> mysqlEnvironment = map(mysql.get("environment"));
        assertRequired(mysqlEnvironment.get("MYSQL_ROOT_PASSWORD"),
                "YICORE_DB_ROOT_PASSWORD");
        assertRequired(mysqlEnvironment.get("MYSQL_PASSWORD"),
                "YICORE_DB_PASSWORD");
        assertEquals("${YICORE_DB_USER:-yicore}", mysqlEnvironment.get("MYSQL_USER"));

        assertEquals(
                List.of("127.0.0.1:${YICORE_REDIS_HOST_PORT:-6379}:6379"),
                redis.get("ports"));
        Map<String, Object> redisEnvironment = map(redis.get("environment"));
        assertRequired(redisEnvironment.get("REDIS_PASSWORD"),
                "YICORE_REDIS_PASSWORD");
        assertTrue(((List<?>) redis.get("command")).contains("--requirepass"));

        Map<String, Object> serverEnvironment = map(server.get("environment"));
        assertEquals("${YICORE_DB_USER:-yicore}",
                serverEnvironment.get("SPRING_DATASOURCE_USERNAME"));
        assertRequired(serverEnvironment.get("SPRING_DATASOURCE_PASSWORD"),
                "YICORE_DB_PASSWORD");
        assertRequired(serverEnvironment.get("YICORE_REDIS_PASSWORD"),
                "YICORE_REDIS_PASSWORD");
        assertRequired(serverEnvironment.get("YICORE_SECURITY_JWT_SECRET"),
                "YICORE_JWT_SECRET");
        assertRequired(serverEnvironment.get("YICORE_SECURITY_BOOTSTRAP_TOKEN"),
                "YICORE_BOOTSTRAP_TOKEN");
    }

    @Test
    void examplesDoNotContainUsableDeploymentSecrets() throws IOException {
        Properties env = new Properties();
        try (java.io.Reader reader = Files.newBufferedReader(repository.resolve(".env.example"))) {
            env.load(reader);
        }
        assertEquals("yicore", env.getProperty("YICORE_DB_USER"));
        for (String name : List.of(
                "YICORE_DB_ROOT_PASSWORD",
                "YICORE_DB_PASSWORD",
                "YICORE_REDIS_PASSWORD",
                "YICORE_JWT_SECRET",
                "YICORE_BOOTSTRAP_TOKEN")) {
            assertEquals("", env.getProperty(name), name + " must be supplied by the operator");
        }

        String application = Files.readString(repository.resolve(
                "yicore-server/src/main/resources/application.yml"));
        assertFalse(application.contains("change-me-use-long-secret-hs256-key!!"));
        assertFalse(application.contains("password: change-me"));
        assertFalse(application.contains("username: root"));
    }

    @Test
    void loginProtectionUnlockIsDisabledByDefaultEverywhere() throws IOException {
        Map<String, Object> application = yaml(repository.resolve(
                "yicore-server/src/main/resources/application.yml"));
        Map<String, Object> yicore = map(application.get("yicore"));
        Map<String, Object> security = map(yicore.get("security"));
        assertEquals(
                "${YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK:false}",
                security.get("allow-login-protection-unlock"));

        Properties env = new Properties();
        try (java.io.Reader reader = Files.newBufferedReader(repository.resolve(".env.example"))) {
            env.load(reader);
        }
        assertEquals("false", env.getProperty("YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK"));

        Map<String, Object> compose = yaml(repository.resolve("docker-compose.yml"));
        Map<String, Object> services = map(compose.get("services"));
        Map<String, Object> server = map(services.get("yicore-server"));
        Map<String, Object> environment = map(server.get("environment"));
        assertEquals(
                "${YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK:-false}",
                environment.get("YICORE_SECURITY_ALLOW_LOGIN_PROTECTION_UNLOCK"));
    }

    @Test
    void corsOriginsAreConfigurableAcrossRuntimeAndExample() throws IOException {
        Map<String, Object> application = yaml(repository.resolve(
                "yicore-server/src/main/resources/application.yml"));
        Map<String, Object> security = map(map(application.get("yicore")).get("security"));
        assertEquals(
                "${YICORE_CORS_ALLOWED_ORIGINS:" + DEFAULT_CORS_ORIGINS + "}",
                security.get("cors-allowed-origins"));

        Properties env = new Properties();
        try (java.io.Reader reader = Files.newBufferedReader(repository.resolve(".env.example"))) {
            env.load(reader);
        }
        assertEquals(DEFAULT_CORS_ORIGINS,
                env.getProperty("YICORE_CORS_ALLOWED_ORIGINS"));

        Map<String, Object> compose = yaml(repository.resolve("docker-compose.yml"));
        Map<String, Object> server = map(map(compose.get("services")).get("yicore-server"));
        Map<String, Object> environment = map(server.get("environment"));
        assertEquals(
                "${YICORE_CORS_ALLOWED_ORIGINS:-" + DEFAULT_CORS_ORIGINS + "}",
                environment.get("YICORE_SECURITY_CORS_ALLOWED_ORIGINS"));
    }

    @Test
    void ciRunsMySqlMigrationsAgainstHealthyFixedMySqlService() throws IOException {
        Map<String, Object> workflow = yaml(repository.resolve(".github/workflows/ci.yml"));
        Map<String, Object> jobs = map(workflow.get("jobs"));
        Map<String, Object> backend = map(jobs.get("backend"));
        assertTrue(backend.containsKey("services"), "backend job must define services");
        Map<String, Object> services = map(backend.get("services"));
        assertTrue(services.containsKey("mysql"), "backend job must define MySQL");
        Map<String, Object> mysql = map(services.get("mysql"));

        assertEquals(MYSQL_IMAGE, mysql.get("image"));
        assertEquals(List.of("33307:3306"), mysql.get("ports"));
        Map<String, Object> environment = map(mysql.get("env"));
        String password = String.valueOf(environment.get("MYSQL_ROOT_PASSWORD"));
        assertFalse(password.isBlank());
        String options = String.valueOf(mysql.get("options"));
        assertTrue(options.contains("mysqladmin ping"));
        assertTrue(options.contains("--health-interval="));
        assertTrue(options.contains("--health-timeout="));
        assertTrue(options.contains("--health-retries="));

        Map<String, Object> reactorStep = ((List<?>) backend.get("steps")).stream()
                .map(DeploymentSecurityConfigurationTest::map)
                .filter(step -> String.valueOf(step.get("name")).startsWith("Test full reactor"))
                .findFirst()
                .orElseThrow();
        String command = String.valueOf(reactorStep.get("run"));
        assertTrue(command.contains("-Dyicore.mysql.it=true"));
        assertTrue(command.contains(
                "-Dyicore.mysql.url=jdbc:mysql://127.0.0.1:33307/"));
        assertTrue(command.contains("-Dyicore.mysql.user=root"));
        assertTrue(command.contains("-Dyicore.mysql.password=" + password));
    }

    @Test
    void workflowsScanPackagedJavaArtifactsWithRootfsMode() throws IOException {
        Map<String, String> backendJobs = Map.of(
                "ci.yml", "backend",
                "release.yml", "backend-verify");

        for (Map.Entry<String, String> entry : backendJobs.entrySet()) {
            Map<String, Object> workflow = yaml(repository.resolve(
                    ".github/workflows/" + entry.getKey()));
            Map<String, Object> backend = map(map(workflow.get("jobs")).get(entry.getValue()));
            Map<String, Object> options = map(
                    step(backend, "Scan Maven runtime artifacts").get("with"));

            assertEquals("rootfs", options.get("scan-type"), entry.getKey());
            assertEquals("target/security-scan", options.get("scan-ref"), entry.getKey());
            assertEquals("vuln", options.get("scanners"), entry.getKey());
            assertEquals("library", options.get("vuln-type"), entry.getKey());
            assertEquals("1", options.get("exit-code"), entry.getKey());
            assertEquals("false", options.get("ignore-unfixed"), entry.getKey());
            assertEquals("HIGH,CRITICAL", options.get("severity"), entry.getKey());
        }
    }

    @Test
    void releasePublishesOnlyAfterCompleteBackendAndFrontendVerification()
            throws IOException {
        String release = Files.readString(repository.resolve(".github/workflows/release.yml"));

        assertTrue(release.contains("version:"));
        assertTrue(release.contains("backend-verify:"));
        assertTrue(release.contains("frontend-verify:"));
        assertTrue(release.contains(
                "needs: [version, backend-verify, frontend-verify]"));
        // verify 同时执行 Worker shaded JAR 的 Failsafe 集成测试。
        assertTrue(release.contains("./mvnw -B --no-transfer-progress clean verify"));
        assertFalse(release.contains("clean package"));
        assertTrue(release.contains("node scripts/verify-worker-failsafe-report.mjs"));
        assertTrue(release.contains("-Dyicore.mysql.it=true"));
        assertTrue(release.contains("npm run test:unit -- --run"));
        assertTrue(release.contains("npm run lint"));
        assertTrue(release.contains("npm run build"));
        assertTrue(release.contains("npm run check:bundle"));
        assertTrue(release.contains("npm run test:e2e"));
        // -DskipTests 仅允许出现在 frontend-verify 的 real-backend smoke 打包步骤
        // （只为浏览器冒烟产出运行时 jar，全量测试仍由 backend-verify 的 clean verify 承担）
        assertEquals(1, release.split("-DskipTests", -1).length - 1,
                "release.yml 中 -DskipTests 仅允许出现在 real-backend smoke 的打包步骤");
        assertTrue(release.contains("install -DskipTests"));
        assertTrue(release.contains("-f examples/sms-gateway/pom.xml verify"));
        assertTrue(release.contains("export YICORE_DEMO_SMS_ENABLED=true"));
    }

    @Test
    void verificationJobsDoNotInheritReleaseWritePermissions() throws IOException {
        Map<String, Object> workflow = yaml(repository.resolve(
                ".github/workflows/release.yml"));
        Map<String, Object> topLevelPermissions = map(workflow.get("permissions"));
        assertEquals(Map.of("contents", "read"), topLevelPermissions);

        Map<String, Object> jobs = map(workflow.get("jobs"));
        assertTrue(map(jobs.get("backend-verify")).get("permissions") == null);
        assertTrue(map(jobs.get("frontend-verify")).get("permissions") == null);

        Map<String, Object> imagePermissions = map(map(jobs.get("images")).get("permissions"));
        assertEquals("write", imagePermissions.get("packages"));
        assertEquals("write", imagePermissions.get("id-token"));
        assertEquals("write", imagePermissions.get("attestations"));
        assertEquals(Map.of("contents", "write"),
                map(map(jobs.get("github-release")).get("permissions")));
    }

    @Test
    void releaseInjectsOneValidatedVersionIntoEveryArtifact() throws IOException {
        String release = Files.readString(repository.resolve(".github/workflows/release.yml"));
        String uiDockerfile = Files.readString(repository.resolve("docker/ui/Dockerfile"));
        String workerPom = Files.readString(repository.resolve("yicore-script-worker/pom.xml"));
        String application = Files.readString(repository.resolve(
                "yicore-server/src/main/resources/application.yml"));
        String layout = Files.readString(repository.resolve(
                "yicore-ui/src/layout/AppLayout.vue"));

        assertTrue(release.contains("run: node scripts/release-version.mjs"));
        assertTrue(release.contains(
                "version: ${{ steps.release-version.outputs.value }}"));
        assertTrue(release.contains(
                "-Drevision=${{ needs.version.outputs.version }}"));
        assertTrue(release.contains("VERSION=${{ needs.version.outputs.version }}"));
        assertTrue(uiDockerfile.contains("ARG VERSION"));
        assertTrue(uiDockerfile.contains("npm version \"${VERSION}\" --no-git-tag-version"));
        assertTrue(uiDockerfile.contains("VITE_VERSION=\"${VERSION}\" npm run build"));
        assertTrue(workerPom.contains("<finalName>yicore-script-worker</finalName>"));
        assertTrue(application.contains(
                "worker-jar: yicore-script-worker/target/yicore-script-worker.jar"));
        assertFalse(application.contains("yicore-script-worker-0.1.0.jar"));
        assertTrue(layout.contains("__APP_VERSION__"));
        assertFalse(layout.contains("YiCore 0.1.0"));
    }

    @Test
    void workerArtifactNameMatchesRuntimeDefaultsAndQuickstarts() throws IOException {
        Path expected = Path.of(
                "yicore-script-worker", "target", "yicore-script-worker.jar");
        String expectedText = "yicore-script-worker/target/yicore-script-worker.jar";
        String versionedName = "yicore-script-worker-0.1.0.jar";
        String application = Files.readString(repository.resolve(
                "yicore-server/src/main/resources/application.yml"));
        String quickstart = Files.readString(repository.resolve("docs/quickstart.md"));
        String quickstartEn = Files.readString(repository.resolve("docs/quickstart_EN.md"));

        assertAll(
                () -> assertEquals(expected,
                        new RuntimePlatformProperties().getWorkerJar()),
                () -> assertTrue(application.contains("worker-jar: " + expectedText)),
                () -> assertTrue(quickstart.contains(expectedText)),
                () -> assertTrue(quickstartEn.contains(expectedText)),
                () -> assertFalse(application.contains(versionedName)),
                () -> assertFalse(quickstart.contains(versionedName)),
                () -> assertFalse(quickstartEn.contains(versionedName)));
    }

    @Test
    void releaseRestrictsManualPublicationAndProtectsStableVersions() throws IOException {
        Map<String, Object> workflow = yaml(repository.resolve(".github/workflows/release.yml"));
        Map<String, Object> jobs = map(workflow.get("jobs"));
        Map<String, Object> version = map(jobs.get("version"));
        Map<String, Object> resolveVersion = step(version, "Resolve and validate release version");
        Map<String, Object> versionEnvironment = map(resolveVersion.get("env"));
        assertEquals("${{ github.event.repository.default_branch }}",
                versionEnvironment.get("DEFAULT_BRANCH"));
        String versionCommand = String.valueOf(resolveVersion.get("run"));
        assertEquals("node scripts/release-version.mjs", versionCommand.trim());
        assertEquals("${{ github.event_name }}", versionEnvironment.get("EVENT_NAME"));
        assertEquals("${{ github.ref_name }}", versionEnvironment.get("REF_NAME"));
        assertEquals("${{ github.ref_type }}", versionEnvironment.get("REF_TYPE"));

        Map<String, Object> images = map(jobs.get("images"));
        Map<String, Object> promote = map(jobs.get("promote"));
        for (Map<String, Object> publisher : List.of(images, promote)) {
            assertEquals("release", publisher.get("environment"));
            Map<String, Object> concurrency = map(publisher.get("concurrency"));
            assertEquals("release-${{ needs.version.outputs.version }}-${{ matrix.component }}",
                    concurrency.get("group"));
            assertEquals(Boolean.FALSE, concurrency.get("cancel-in-progress"));
        }
        Map<String, Object> refusalStep =
                step(promote, "Verify immutable SemVer tag identity");
        assertEquals("${{ fromJSON(steps.release-metadata.outputs.json).tags[0] }}",
                map(refusalStep.get("env")).get("FULL_TAG"));
        assertEquals("node scripts/verify-release-tag.mjs", refusalStep.get("run"));
        assertTrue(stepIndex(promote, "Verify immutable SemVer tag identity")
                < stepIndex(promote, "Promote verified release tags"));
    }

    @Test
    void releasePromotesStableTagsOnlyAfterEvidenceAndSigning() throws IOException {
        Map<String, Object> workflow = yaml(repository.resolve(".github/workflows/release.yml"));
        Map<String, Object> jobs = map(workflow.get("jobs"));
        Map<String, Object> images = map(jobs.get("images"));
        Map<String, Object> smoke = map(jobs.get("image-smoke"));
        Map<String, Object> promote = map(jobs.get("promote"));
        assertEquals(List.of("version", "backend-verify", "frontend-verify"), images.get("needs"));
        assertEquals("images", smoke.get("needs"));
        assertEquals(List.of("version", "images", "image-smoke"), promote.get("needs"));
        assertEquals(List.of("version", "promote"), map(jobs.get("github-release")).get("needs"));
        assertFalse(smoke.containsKey("if"), "smoke must not be conditionally skipped");
        assertFalse(promote.containsKey("if"), "promotion must require successful prerequisites");
        assertFalse(smoke.containsKey("continue-on-error"));
        assertFalse(promote.containsKey("continue-on-error"));
        assertFalse(images.containsKey("continue-on-error"));
        assertEquals("${{ matrix.runner }}", smoke.get("runs-on"));
        assertEquals(List.of(Map.of("arch", "amd64", "runner", "ubuntu-24.04"),
                        Map.of("arch", "arm64", "runner", "ubuntu-24.04-arm")),
                map(map(smoke.get("strategy")).get("matrix")).get("include"));
        Map<String, Object> build = step(images, "Build and push staging image");
        assertEquals("${{ steps.staging-metadata.outputs.tags }}",
                map(build.get("with")).get("tags"));

        int descriptor = stepIndex(images, "Record immutable staging image for runtime gates and promotion");
        for (String prerequisite : List.of(
                "Scan immutable staging image",
                "Generate SPDX JSON SBOM",
                "Attest build provenance",
                "Attest SBOM",
                "Sign image with GitHub OIDC")) {
            assertFalse(step(images, prerequisite).containsKey("if"), prerequisite);
            assertFalse(step(images, prerequisite).containsKey("continue-on-error"), prerequisite);
            assertTrue(stepIndex(images, prerequisite) < descriptor,
                    prerequisite + " must finish before the promotion descriptor is recorded");
        }
        String image = "${{ steps.image.outputs.name }}";
        String digest = "${{ steps.build.outputs.digest }}";
        assertEquals(image + "@" + digest,
                map(step(images, "Scan immutable staging image").get("with")).get("image-ref"));
        assertEquals(image + "@" + digest,
                map(step(images, "Generate SPDX JSON SBOM").get("with")).get("image"));
        for (String attestation : List.of("Attest build provenance", "Attest SBOM")) {
            Map<String, Object> options = map(step(images, attestation).get("with"));
            assertEquals(image, options.get("subject-name"));
            assertEquals(digest, options.get("subject-digest"));
        }
        Map<String, Object> signature = step(images, "Sign image with GitHub OIDC");
        assertEquals(Map.of("IMAGE", image, "DIGEST", digest), map(signature.get("env")));
        assertTrue(String.valueOf(signature.get("run")).contains("cosign sign --yes \"${IMAGE}@${DIGEST}\""));
        Map<String, Object> record = step(images, "Record immutable staging image for runtime gates and promotion");
        assertEquals(image, map(record.get("env")).get("IMAGE"));
        assertEquals(digest, map(record.get("env")).get("DIGEST"));
        assertEquals("${{ steps.release-metadata.outputs.tags }}",
                map(record.get("env")).get("RELEASE_TAGS"));
        assertTrue(String.valueOf(record.get("run")).contains("digest: process.env.DIGEST"));
        Map<String, Object> upload = map(step(images, "Upload immutable staging image descriptor").get("with"));
        assertEquals("release-image-${{ matrix.component }}", upload.get("name"));
        assertEquals("release-image.json", upload.get("path"));
        assertTrue(descriptor < stepIndex(images, "Upload immutable staging image descriptor"));
        Map<String, Object> download = map(step(smoke, "Download immutable server image descriptor").get("with"));
        assertEquals(Map.of("name", "release-image-server", "path", "staging"), download);
        Map<String, Object> runSmoke = step(smoke, "Run immutable final image readiness and script execution smoke");
        assertEquals("node scripts/smoke-final-image.mjs staging/release-image.json", runSmoke.get("run"));
        assertFalse(runSmoke.containsKey("if"));
        assertFalse(runSmoke.containsKey("continue-on-error"));
        assertEquals("always()", step(smoke, "Always clean final-image smoke containers and network").get("if"));
        assertEquals(upload.get("name"), map(step(promote, "Download immutable image descriptor").get("with")).get("name"));
        String load = String.valueOf(step(promote, "Load verified image identity and tags").get("run"));
        assertTrue(load.contains("staging/release-image.json"));
        assertTrue(load.contains("IMAGE=${d.image}"));
        assertTrue(load.contains("DIGEST=${d.digest}"));
        assertTrue(load.contains("RELEASE_TAGS<<YICORE_TAGS"));
        String promotion = String.valueOf(step(promote, "Promote verified release tags").get("run"));
        assertTrue(promotion.contains("docker buildx imagetools create --prefer-index=false"));
        assertTrue(promotion.contains("\"${IMAGE}@${DIGEST}\""));
        assertTrue(((List<?>) images.get("steps")).stream().map(DeploymentSecurityConfigurationTest::map)
                .noneMatch(candidate -> "Promote verified release tags".equals(candidate.get("name"))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> yaml(Path path) throws IOException {
        return new Yaml().load(Files.readString(path));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> step(Map<String, Object> job, String name) {
        return ((List<?>) job.get("steps")).stream()
                .map(DeploymentSecurityConfigurationTest::map)
                .filter(candidate -> name.equals(candidate.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing workflow step: " + name));
    }

    private static int stepIndex(Map<String, Object> job, String name) {
        List<?> steps = (List<?>) job.get("steps");
        for (int index = 0; index < steps.size(); index++) {
            if (name.equals(map(steps.get(index)).get("name"))) {
                return index;
            }
        }
        throw new AssertionError("Missing workflow step: " + name);
    }

    private static void assertRequired(Object value, String variable) {
        String text = String.valueOf(value);
        assertTrue(text.startsWith("${" + variable + ":?"), text);
        assertTrue(text.endsWith("}"), text);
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
