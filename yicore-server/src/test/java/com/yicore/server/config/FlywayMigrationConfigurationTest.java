/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlywayMigrationConfigurationTest {

    private static final Pattern TABLE = Pattern.compile(
            "CREATE\\s+TABLE(?:\\s+IF\\s+NOT\\s+EXISTS)?\\s+`?([a-z0-9_]+)`?",
            Pattern.CASE_INSENSITIVE);

    private static final List<String> CURRENT_TABLES = List.of(
            "yc_tenant",
            "yc_user",
            "yc_sys_config",
            "yc_chain_version",
            "yc_chain",
            "yc_script_version",
            "yc_script",
            "yc_exec_log",
            "yc_exec_step",
            "yc_environment",
            "yc_interaction_consumer",
            "yc_interaction_own_key",
            "yc_interaction_nonce",
            "yc_execution_job",
            "yc_callback_delivery",
            "yc_exec_step_archive",
            "yc_execution_job_archive",
            "yc_callback_delivery_archive",
            "yc_exec_log_archive",
            "yc_ref_index",
            "yc_job_trigger",
            "yc_webhook_idempotency",
            "yc_execution_admission",
            "yc_role",
            "yc_permission",
            "yc_user_role",
            "yc_role_permission",
            "yc_menu",
            "yc_resource_grant",
            "yc_audit_log",
            "yc_resource_owner",
            "yc_component",
            "yc_component_version",
            "yc_chain_draft",
            "yc_flow_version",
            "yc_connection",
            "yc_data_operation",
            "yc_data_operation_version",
            "yc_flow_test_case",
            "yc_consumer_flow_grant",
            "yc_gateway_provider",
            "yc_gateway_instance",
            "yc_gateway_nonce",
            "yc_audit_log_archive",
            "yc_environment_connection",
            "yc_flow_release_package",
            "yc_flow_deployment",
            "yc_flow_deployment_history");

    private static final String ARCHIVE_TABLE_REFERENCE =
            "(?:`?[a-z0-9_]+`?\\s*\\.\\s*)?"
                    + "`?yc_[a-z0-9_]*_archive\\b`?";

    private static final Pattern DESTRUCTIVE_ARCHIVE_STATEMENT = Pattern.compile(
            "\\bDROP\\s+(?:TEMPORARY\\s+)?TABLE(?:\\s+IF\\s+EXISTS)?"
                    + "\\s+[^;]*?" + ARCHIVE_TABLE_REFERENCE
                    + "|\\bTRUNCATE(?:\\s+TABLE)?\\s+" + ARCHIVE_TABLE_REFERENCE
                    + "|\\bDELETE(?:\\s+(?:LOW_PRIORITY|QUICK|IGNORE))*"
                    + "\\s+FROM\\s+" + ARCHIVE_TABLE_REFERENCE
                    + "|\\bDELETE(?:\\s+(?:LOW_PRIORITY|QUICK|IGNORE))*\\s+"
                    + "`?(?<fromTarget>[a-z0-9_]+)`?\\s+FROM\\s+"
                    + ARCHIVE_TABLE_REFERENCE
                    + "\\s+(?:AS\\s+)?`?\\k<fromTarget>`?(?=\\s|,|;|$)"
                    + "|\\bDELETE(?:\\s+(?:LOW_PRIORITY|QUICK|IGNORE))*"
                    + "\\s+FROM\\s+`?(?<usingTarget>[a-z0-9_]+)`?\\s+USING\\s+"
                    + ARCHIVE_TABLE_REFERENCE
                    + "\\s+(?:AS\\s+)?`?\\k<usingTarget>`?(?=\\s|,|;|$)"
                    + "|\\bALTER\\s+TABLE\\s+" + ARCHIVE_TABLE_REFERENCE
                    + "[^;]*\\b(?:DROP|TRUNCATE)\\s+PARTITION\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MYSQL_VERSION_COMMENT = Pattern.compile(
            "/\\*!\\d{5,6}\\s+(.*?)\\*/", Pattern.DOTALL);

    private static final Pattern SQL_LITERAL_OR_COMMENT = Pattern.compile(
            "'(?:''|\\\\.|[^'])*'"
                    + "|\"(?:\"\"|\\\\.|[^\"])*\""
                    + "|(?s:/\\*.*?\\*/)"
                    + "|--(?=\\s|$)[^\\r\\n]*"
                    + "|#[^\\r\\n]*");

    private final Path repository = findRepository();

    @Test
    void serverIncludesFlywayStarterAndMysqlSupport() throws IOException {
        String pom = read(repository.resolve("yicore-server/pom.xml"));

        assertTrue(pom.contains("<artifactId>spring-boot-starter-flyway</artifactId>"));
        assertTrue(pom.contains("<artifactId>flyway-mysql</artifactId>"));
    }

    @Test
    void startupRejectsUnmanagedNonEmptySchemas() throws IOException {
        String application = read(repository.resolve(
                "yicore-server/src/main/resources/application.yml"));

        assertTrue(application.contains("baseline-on-migrate: false"));
        assertFalse(application.contains("baseline-version:"));
        assertTrue(application.contains("validate-on-migrate: true"));
        assertTrue(application.contains("clean-disabled: true"));
    }

    @Test
    void repositoryContainsOnlyTheCompleteInitialSchema() throws IOException {
        Path migrations = repository.resolve(
                "yicore-server/src/main/resources/db/migration");
        List<String> files;
        try (var paths = Files.list(migrations)) {
            files = paths.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
        String versionOne = read(migrations.resolve("V1__current_schema.sql"));

        assertEquals(List.of("V1__current_schema.sql"), files);
        assertEquals(new LinkedHashSet<>(CURRENT_TABLES), tables(versionOne));
        assertFalse(Pattern.compile("CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS",
                Pattern.CASE_INSENSITIVE).matcher(versionOne).find());
        assertFalse(Pattern.compile("\\bALTER\\s+TABLE\\b|\\bINSERT\\s+IGNORE\\b",
                Pattern.CASE_INSENSITIVE).matcher(versionOne).find());
        assertFalse(Pattern.compile("\\b(DROP|TRUNCATE)\\b",
                Pattern.CASE_INSENSITIVE).matcher(executableSql(versionOne)).find());

        for (String table : List.of("yc_environment", "yc_environment_connection",
                "yc_flow_release_package", "yc_flow_deployment", "yc_flow_deployment_history")) {
            assertTrue(tables(versionOne).contains(table), "Missing table: " + table);
        }
        assertContains(tableDefinition(versionOne, "yc_exec_log"),
                "environment_code varchar(32) not null default 'production'");
        assertContains(tableDefinition(versionOne, "yc_flow_deployment"),
                "package_hash char(64) not null");
        assertContains(versionOne, "('development', '开发', 1), ('test', '测试', 2), ('production', '生产', 3)");
        assertContains(versionOne, "('flow:deploy', '晋级流程环境版本', 'flow')");
    }

    @Test
    void dockerLeavesSchemaCreationToFlyway() throws IOException {
        String compose = read(repository.resolve("docker-compose.yml"));

        assertFalse(compose.contains("/docker-entrypoint-initdb.d"));
        assertFalse(Files.exists(repository.resolve("sql/yc_init.sql")));
        assertFalse(Files.exists(repository.resolve("sql/docker/yc_engine_tables.sql")));
        assertFalse(Files.exists(repository.resolve("sql/yc_job_trigger.sql")));
    }

    @Test
    void versionOneDefinesFinalAdminAndInteractionSchema() throws IOException {
        String schema = versionOne();
        String admin = tableDefinition(schema, "yc_user");

        assertContains(admin, "token_version bigint not null default 1");
        assertContains(admin,
                "constraint chk_yc_user_token_version check (token_version > 0)");
        for (String table : List.of(
                "yc_interaction_consumer",
                "yc_interaction_own_key",
                "yc_interaction_nonce")) {
            assertTrue(tables(schema).contains(table), "Missing table: " + table);
        }
        assertContains(tableDefinition(schema, "yc_interaction_nonce"),
                "unique key uk_yc_interaction_nonce (consumer_code, nonce_hash)");
    }

    @Test
    void versionOneDefinesFinalExecutionAndTraceIndexes() throws IOException {
        String versionOne = versionOne();
        String job = tableDefinition(versionOne, "yc_execution_job");

        assertContains(job, "'failed', 'indeterminate', 'cancelled'");
        assertContains(job,
                "key idx_yc_execution_job_retention (status, completed_at, exec_id)");
        assertContains(tableDefinition(versionOne, "yc_callback_delivery"),
                "key idx_yc_callback_delivery_retention "
                        + "(status, completed_at, delivery_id)");
        String log = tableDefinition(versionOne, "yc_exec_log");
        assertContains(log, "key idx_yc_exec_log_retention (end_time, id)");
        assertContains(log, "key idx_yc_exec_log_trace_workspace "
                + "(start_time, success, trace_status, duration_ms)");
    }

    @Test
    void versionOneDefinesRetentionAndArchiveStructures() throws IOException {
        String versionOne = versionOne();

        assertFalse(normalize(tableDefinition(versionOne, "yc_exec_step"))
                .contains("idx_yc_exec_step_retention"));

        String step = tableDefinition(versionOne, "yc_exec_step_archive");
        assertContains(step, "primary key (id, terminal_at)");
        assertContains(step, "unique key uk_yc_exec_step_archive_sequence "
                + "(exec_id, step_order, terminal_at)");
        assertContains(step, "key idx_yc_exec_step_archive_terminal (terminal_at, id)");

        String job = tableDefinition(versionOne, "yc_execution_job_archive");
        assertContains(job, "primary key (exec_id, terminal_at)");
        assertContains(job, "unique key uk_yc_execution_job_archive_trace "
                + "(trace_id, terminal_at)");
        assertContains(job, "unique key uk_yc_execution_job_archive_dedup "
                + "(dedup_key, terminal_at)");
        assertContains(job, "key idx_yc_execution_job_archive_terminal "
                + "(terminal_at, exec_id)");
        String statusCheckPattern =
                "constraint chk_yc_execution_job_archive_status check "
                        + "\\(status in \\(\\s*'queued'\\s*,\\s*'running'\\s*,\\s*"
                        + "'succeeded'\\s*,\\s*'failed'\\s*,\\s*'indeterminate'\\s*,\\s*"
                        + "'cancelled'\\s*\\)\\)";
        assertTrue(Pattern.compile(statusCheckPattern).matcher(job).find(),
                "Missing archive status CHECK");
        assertFalse(Pattern.compile(statusCheckPattern + "\\s+not enforced\\b")
                        .matcher(job).find(),
                "Archive status CHECK must be enforced");

        String callback = tableDefinition(versionOne, "yc_callback_delivery_archive");
        assertContains(callback, "primary key (delivery_id, terminal_at)");
        assertContains(callback, "unique key uk_yc_callback_delivery_archive_exec_event "
                + "(exec_id, event_type, terminal_at)");
        assertContains(callback, "unique key uk_yc_callback_delivery_archive_key "
                + "(delivery_key, terminal_at)");
        assertContains(callback, "key idx_yc_callback_delivery_archive_terminal "
                + "(terminal_at, delivery_id)");

        String log = tableDefinition(versionOne, "yc_exec_log_archive");
        assertContains(log, "unfinished_flag tinyint(1) generated always as "
                + "(success is null and trace_status in ('pending', 'running')) stored");
        assertContains(log, "primary key (id, terminal_at)");
        assertContains(log, "unique key uk_yc_exec_log_archive_trace "
                + "(trace_id, terminal_at)");
        assertContains(log, "key idx_yc_exec_log_archive_terminal (terminal_at, id)");
    }

    @Test
    void permanentArchiveDestructiveStatementGateCoversAllForms() {
        for (String statement : List.of(
                "DROP TABLE `yc_exec_log_archive`",
                "DROP TABLE tmp, `audit`.`yc_exec_log_archive`",
                "TRUNCATE yc_exec_log_archive",
                "TRUNCATE TABLE `yc_exec_log_archive`",
                "TRUNCATE TABLE yicore.yc_exec_log_archive",
                "DELETE FROM yc_exec_log_archive",
                "DELETE LOW_PRIORITY QUICK FROM yicore.yc_exec_log_archive",
                "DELETE a FROM yc_exec_log_archive AS a WHERE a.id = 1",
                "DELETE FROM a USING yc_exec_log_archive AS a WHERE a.id = 1",
                "ALTER TABLE `yc_exec_log_archive` DROP PARTITION p_202608",
                "ALTER TABLE yicore.yc_exec_log_archive DROP PARTITION p_202608",
                "ALTER TABLE yc_exec_log_archive TRUNCATE PARTITION p_202608",
                "/*!80000 DROP TABLE yc_exec_log_archive */")) {
            assertTrue(containsDestructiveArchiveStatement(statement),
                    () -> "Destructive archive statement was accepted: " + statement);
        }
        for (String statement : List.of(
                "CREATE TABLE `yc_exec_log_archive` (`id` BIGINT NOT NULL)",
                "-- DELETE FROM yc_exec_log_archive\nSELECT 1",
                "/* ALTER TABLE yc_exec_log_archive DROP PARTITION p_202608 */ SELECT 1",
                "SELECT 'DROP TABLE yc_exec_log_archive'")) {
            assertFalse(containsDestructiveArchiveStatement(statement),
                    () -> "Safe SQL was rejected: " + statement);
        }
        assertTrue(tables("-- CREATE TABLE IF NOT EXISTS `yc_fake_archive` (id BIGINT)")
                .isEmpty());
        assertFalse(normalize("/* ADD KEY idx_yc_exec_log_retention (end_time, id) */")
                .contains("idx_yc_exec_log_retention"));
    }

    private static Set<String> tables(String sql) {
        Set<String> tables = new LinkedHashSet<>();
        Matcher matcher = TABLE.matcher(stripSqlComments(sql));
        while (matcher.find()) {
            tables.add(matcher.group(1));
        }
        return tables;
    }

    private static boolean containsDestructiveArchiveStatement(String sql) {
        return DESTRUCTIVE_ARCHIVE_STATEMENT.matcher(executableSql(sql)).find();
    }

    private static String executableSql(String sql) {
        StringBuilder result = new StringBuilder();
        Matcher matcher = MYSQL_VERSION_COMMENT.matcher(sql);
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group(1)));
        }
        matcher.appendTail(result);
        return SQL_LITERAL_OR_COMMENT.matcher(result).replaceAll(" ");
    }

    private static String stripSqlComments(String sql) {
        StringBuilder result = new StringBuilder();
        Matcher matcher = SQL_LITERAL_OR_COMMENT.matcher(sql);
        while (matcher.find()) {
            String token = matcher.group();
            matcher.appendReplacement(result,
                    token.startsWith("'") || token.startsWith("\"")
                            ? Matcher.quoteReplacement(token)
                            : " ");
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String tableDefinition(String sql, String table) {
        String normalized = normalize(sql);
        Matcher matcher = Pattern.compile(
                "create table(?: if not exists)? " + Pattern.quote(table)
                        + " \\(.*?\\) engine=.*?;",
                Pattern.DOTALL).matcher(normalized);
        assertTrue(matcher.find(), () -> "Missing table definition: " + table);
        return matcher.group();
    }

    private static void assertContains(String value, String expected) {
        assertTrue(normalize(value).contains(normalize(expected)),
                () -> "Missing SQL fragment: " + expected);
    }

    private String versionOne() throws IOException {
        return read(repository.resolve(
                "yicore-server/src/main/resources/db/migration/V1__current_schema.sql"));
    }

    private static String normalize(String sql) {
        return stripSqlComments(sql).toLowerCase(Locale.ROOT)
                .replace("`", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path);
    }

    private static Path findRepository() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isRegularFile(current.resolve("yicore-server/pom.xml"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("YiCore repository root not found");
    }
}
