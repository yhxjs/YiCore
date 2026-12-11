/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.schema;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineSchemaContractTest {

    private static final List<String> ARCHIVE_TABLES = List.of(
            "yc_exec_step_archive",
            "yc_execution_job_archive",
            "yc_callback_delivery_archive",
            "yc_exec_log_archive");

    private static final List<String> ARCHIVE_PARTITIONS = List.of(
            "p_history:'2026-08-01'",
            "p_202608:'2026-09-01'",
            "p_202609:'2026-10-01'",
            "p_202610:'2026-11-01'",
            "p_202611:'2026-12-01'",
            "p_202612:'2027-01-01'",
            "p_202701:'2027-02-01'",
            "p_202702:'2027-03-01'",
            "p_202703:'2027-04-01'",
            "p_202704:'2027-05-01'",
            "p_202705:'2027-06-01'",
            "p_202706:'2027-07-01'",
            "p_202707:'2027-08-01'",
            "p_202708:'2027-09-01'",
            "p_202709:'2027-10-01'",
            "p_202710:'2027-11-01'",
            "p_202711:'2027-12-01'",
            "p_202712:'2028-01-01'",
            "p_future:maxvalue");

    private static final Pattern SQL_LITERAL_OR_COMMENT = Pattern.compile(
            "'(?:''|\\\\.|[^'])*'"
                    + "|\"(?:\"\"|\\\\.|[^\"])*\""
                    + "|(?s:/\\*.*?\\*/)"
                    + "|--(?=\\s|$)[^\\r\\n]*"
                    + "|#[^\\r\\n]*");

    @Test
    void versionOneDefinesEnginePersistenceModel() throws IOException {
        String sql = versionOne();

        List.of(
                "yc_chain_version", "yc_chain", "yc_script_version", "yc_script",
                "yc_exec_log", "yc_exec_step", "yc_ref_index"
        ).forEach(table -> table(sql, table));

        assertColumn(sql, "yc_chain", "ir_json", "longtext", false);
        assertColumn(sql, "yc_chain_version", "ir_json", "longtext", false);
        assertColumn(sql, "yc_script", "registry_revision", "bigint", false);
        assertColumn(sql, "yc_chain", "registry_revision", "bigint", false);
        assertColumn(sql, "yc_ref_index", "version_no", "int", false);
        assertContains(table(sql, "yc_ref_index"),
                "source varchar(16) not null default 'DRAFT' comment 'DRAFT/VERSION'");
        assertContains(table(sql, "yc_ref_index"),
                "unique key uk_yc_ref_index (ref_type, ref_key, chain_id, source, version_no)");
        assertContains(table(sql, "yc_chain"), "unique key uk_yc_chain_name (chain_name)");
        assertContains(table(sql, "yc_script"), "unique key uk_yc_script_code (script_code)");
        assertContains(table(sql, "yc_chain_version"),
                "unique key uk_yc_chain_version (chain_id, version_no)");
        assertContains(table(sql, "yc_script_version"),
                "unique key uk_yc_script_version (script_id, version_no)");
        assertContains(table(sql, "yc_exec_step"),
                "unique key uk_yc_exec_step_sequence (exec_id, step_order)");

        assertMatches(table(sql, "yc_chain"),
                "compiled_hash char\\(64\\) character set ascii collate ascii_bin not null");
        assertMatches(table(sql, "yc_script"),
                "source_hash char\\(64\\) character set ascii collate ascii_bin not null");
        assertMatches(table(sql, "yc_chain"), "check \\(registry_revision >= 0\\)");
        assertMatches(table(sql, "yc_script"), "check \\(registry_revision >= 0\\)");

        assertPointer(sql, "yc_chain", "draft_version_no",
                "yc_chain_version", "chain_id", false);
        assertPointer(sql, "yc_chain", "published_version_no",
                "yc_chain_version", "chain_id", true);
        assertPointer(sql, "yc_script", "draft_version_no",
                "yc_script_version", "script_id", false);
        assertPointer(sql, "yc_script", "published_version_no",
                "yc_script_version", "script_id", true);
    }

    @Test
    void archiveSchemaPreservesRowsAndUsesTerminalTimePartitions() throws IOException {
        String schema = versionOne();
        for (String archive : ARCHIVE_TABLES) {
            String body = table(schema, archive);
            String definition = tableDefinition(schema, archive);
            assertContains(body, "terminal_at datetime(6) not null");
            assertContains(body, "archived_at datetime(6) not null");
            assertContains(definition, "partition by range columns (terminal_at)");
            assertEquals(ARCHIVE_PARTITIONS, partitions(definition),
                    archive + " partition boundaries");
        }
        String jobArchive = table(schema, "yc_execution_job_archive");
        String statusCheckPattern =
                "constraint chk_yc_execution_job_archive_status check "
                        + "\\(status in \\(\\s*'queued'\\s*,\\s*'running'\\s*,\\s*"
                        + "'succeeded'\\s*,\\s*'failed'\\s*,\\s*'indeterminate'\\s*,\\s*"
                        + "'cancelled'\\s*\\)\\)";
        assertMatches(jobArchive, statusCheckPattern);
        assertFalse(Pattern.compile(statusCheckPattern + "\\s+not enforced\\b")
                        .matcher(jobArchive).find(),
                "Archive status CHECK must be enforced");
    }

    @Test
    void versionOneDefinesInteractionPersistenceAndReplayConstraints() throws IOException {
        String sql = versionOne();

        assertColumn(sql, "yc_interaction_consumer", "id", "bigint", false);
        assertColumn(sql, "yc_interaction_consumer", "consumer_code", "varchar(64)", false);
        assertColumn(sql, "yc_interaction_consumer", "consumer_public_key", "text", false);
        assertColumn(sql, "yc_interaction_consumer", "callback_origin", "varchar(512)", false);
        assertContains(table(sql, "yc_interaction_consumer"),
                "unique key uk_yc_interaction_consumer_code (consumer_code)");

        assertColumn(sql, "yc_interaction_own_key", "id", "bigint", false);
        assertColumn(sql, "yc_interaction_own_key", "scope_type", "varchar(16)", false);
        assertColumn(sql, "yc_interaction_own_key", "scope_ref", "varchar(64)", false);
        assertColumn(sql, "yc_interaction_own_key", "crypto_suite", "varchar(16)", false);
        assertColumn(sql, "yc_interaction_own_key", "private_key_ciphertext", "text", false);
        assertContains(table(sql, "yc_interaction_own_key"),
                "unique key uk_yc_interaction_own_key_scope "
                        + "(scope_type, scope_ref, crypto_suite)");

        assertColumn(sql, "yc_interaction_nonce", "id", "bigint", false);
        assertColumn(sql, "yc_interaction_nonce", "consumer_code", "varchar(64)", false);
        assertColumn(sql, "yc_interaction_nonce", "nonce_hash", "char(64)", false);
        assertColumn(sql, "yc_interaction_nonce", "expires_at", "datetime", false);
        assertContains(table(sql, "yc_interaction_nonce"),
                "unique key uk_yc_interaction_nonce (consumer_code, nonce_hash)");
        assertContains(table(sql, "yc_interaction_nonce"),
                "key idx_yc_interaction_nonce_expires (expires_at)");
    }

    @Test
    void versionOneDefinesRecoverableJobSynchronizationState() throws IOException {
        String sql = versionOne();
        String jobTrigger = table(sql, "yc_job_trigger");

        assertContains(sql, "comment 'NONE|PENDING|SYNCING|SYNCED|FAILED'");
        assertContains(jobTrigger,
                "key idx_job_sync_pending (provider, sync_status, update_time)");
    }

    private static void assertPointer(String sql, String ownerTable, String pointer,
                                      String versionTable, String ownerColumn, boolean nullable) {
        String body = table(sql, ownerTable);
        assertMatches(body, pointer + " int " + (nullable ? "null" : "not null")
                + "(?! default 0)");
        assertContains(body, "foreign key (id, " + pointer + ") references "
                + versionTable + " (" + ownerColumn + ", version_no)");
    }

    private static void assertColumn(String sql, String table, String column,
                                     String type, boolean nullable) {
        assertMatches(table(sql, table), "(?:^|[ ,])" + Pattern.quote(column) + " "
                + Pattern.quote(type) + " " + (nullable ? "null" : "not null"));
    }

    private static String table(String sql, String table) {
        String normalized = normalizeDdl(sql);
        var matcher = Pattern.compile("create table(?: if not exists)? " + Pattern.quote(table)
                + " \\((.*?)\\) engine=", Pattern.DOTALL).matcher(normalized);
        assertTrue(matcher.find(), () -> "Missing table: " + table);
        return matcher.group(1);
    }

    private static String tableDefinition(String sql, String table) {
        String normalized = normalizeDdl(sql);
        var matcher = Pattern.compile("create table(?: if not exists)? " + Pattern.quote(table)
                + " \\(.*?\\) engine=.*?;", Pattern.DOTALL).matcher(normalized);
        assertTrue(matcher.find(), () -> "Missing table definition: " + table);
        return matcher.group();
    }

    private static List<String> partitions(String definition) {
        List<String> partitions = new ArrayList<>();
        var matcher = Pattern.compile(
                "partition (\\w+) values less than \\(([^)]+)\\)")
                .matcher(normalize(definition));
        while (matcher.find()) {
            partitions.add(matcher.group(1) + ":" + matcher.group(2));
        }
        return partitions;
    }

    private static String versionOne() throws IOException {
        Path module = Path.of(System.getProperty("basedir")).toAbsolutePath();
        return Files.readString(module.getParent().resolve(
                "yicore-server/src/main/resources/db/migration/V1__current_schema.sql"));
    }

    private static void assertContains(String value, String expected) {
        assertTrue(normalize(value).contains(normalize(expected)),
                () -> "Missing SQL fragment: " + expected);
    }

    private static void assertMatches(String value, String regex) {
        assertTrue(Pattern.compile(regex).matcher(normalize(value)).find(),
                () -> "Missing SQL pattern: " + regex);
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

    private static String normalizeDdl(String sql) {
        return normalize(stripSqlComments(sql));
    }

    private static String normalize(String sql) {
        return sql.toLowerCase(Locale.ROOT)
                .replace("`", "")
                .replaceAll("int\\(\\d+\\)", "int")
                .replaceAll("bigint\\(\\d+\\)", "bigint")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
