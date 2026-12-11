/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class FlywayMySqlMigrationIntegrationTest {

    private static final String ADMIN_URL = System.getProperty(
            "yicore.mysql.url",
            "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS =
            "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";

    private static final List<String> ARCHIVE_PARTITIONS = List.of(
            "p_history:2026-08-01",
            "p_202608:2026-09-01",
            "p_202609:2026-10-01",
            "p_202610:2026-11-01",
            "p_202611:2026-12-01",
            "p_202612:2027-01-01",
            "p_202701:2027-02-01",
            "p_202702:2027-03-01",
            "p_202703:2027-04-01",
            "p_202704:2027-05-01",
            "p_202705:2027-06-01",
            "p_202706:2027-07-01",
            "p_202707:2027-08-01",
            "p_202708:2027-09-01",
            "p_202709:2027-10-01",
            "p_202710:2027-11-01",
            "p_202711:2027-12-01",
            "p_202712:2028-01-01",
            "p_future:maxvalue");

    @Test
    void migratesEmptySchemaOnceAndRejectsUnmanagedNonEmptySchema() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String emptySchema = "yicore_flyway_it_empty_" + suffix;
        String unmanagedSchema = "yicore_flyway_it_unmanaged_" + suffix;
        try {
            createSchema(emptySchema);
            createSchema(unmanagedSchema);
            execute(unmanagedSchema,
                    "CREATE TABLE unmanaged_marker (id BIGINT NOT NULL PRIMARY KEY)");

            Flyway emptyFlyway = flyway(emptySchema);
            emptyFlyway.migrate();
            assertEquals("1", emptyFlyway.info().current().getVersion().getVersion());
            assertEquals(List.of("1:SQL:true"), history(emptySchema));
            emptyFlyway.migrate();
            assertEquals(List.of("1:SQL:true"), history(emptySchema));

            FlywayException failure = assertThrows(
                    FlywayException.class, () -> flyway(unmanagedSchema).migrate());
            assertTrue(failure.getMessage().toLowerCase(Locale.ROOT)
                    .contains("non-empty schema"));

            assertEquals(48, businessTableCount(emptySchema));
            assertEquals("3", scalar(emptySchema, "SELECT COUNT(*) FROM yc_environment"));
            assertVisibleIndexColumns(emptySchema, "yc_gateway_instance", "idx_yc_gateway_instance_expiry", "expires_at");
            assertEquals("1", scalar(emptySchema, "SELECT id FROM yc_execution_admission"));
            assertVisibleIndexColumns(emptySchema, "yc_execution_job",
                    "idx_yc_execution_job_admission", "status", "consumer_code");
            assertVisibleIndexColumns(emptySchema, "yc_webhook_idempotency",
                    "PRIMARY", "idempotency_key");
            assertVisibleIndexColumns(emptySchema, "yc_webhook_idempotency",
                    "idx_yc_webhook_idempotency_expires", "expires_at");
            assertInteractionTablesExist(emptySchema);
            assertAdminTokenVersionExists(emptySchema);
            assertExecutionJobTableExists(emptySchema);
            assertCallbackDeliveryTableExists(emptySchema);
            assertRetentionIndexes(emptySchema);
            assertTraceWorkspaceIndex(emptySchema);
            assertVisibleIndexColumns(emptySchema, "yc_exec_step",
                    "idx_yc_exec_step_metrics",
                    "exec_id", "event_type", "node_id", "node_name",
                    "node_type", "success", "duration_ms", "chain_code");
            assertVisibleIndexColumns(emptySchema, "yc_exec_log",
                    "idx_yc_exec_log_chain_start",
                    "chain_name", "start_time", "execute_mode");
            assertArchiveTablesExist(emptySchema);
        } finally {
            dropSchema(emptySchema);
            dropSchema(unmanagedSchema);
        }
    }

    private static Flyway flyway(String schema) {
        return Flyway.configure()
                .dataSource(schemaUrl(schema), USER, PASSWORD)
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .cleanDisabled(true)
                .load();
    }

    private static List<String> history(String schema) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = connect(schema);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT version, type, success FROM flyway_schema_history ORDER BY installed_rank")) {
            while (result.next()) {
                rows.add(result.getString(1) + ":" + result.getString(2) + ":" + result.getBoolean(3));
            }
        }
        return rows;
    }

    private static int businessTableCount(String schema) throws SQLException {
        return Integer.parseInt(scalar(schema,
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name <> 'flyway_schema_history'"));
    }

    private static void assertInteractionTablesExist(String schema) throws SQLException {
        assertEquals("3", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name IN "
                        + "('yc_interaction_consumer', 'yc_interaction_own_key', "
                        + "'yc_interaction_nonce')"));
    }

    private static void assertAdminTokenVersionExists(String schema) throws SQLException {
        assertEquals("1", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_user' "
                        + "AND column_name = 'token_version'"));
    }

    private static void assertExecutionJobTableExists(String schema) throws SQLException {
        assertEquals("1", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_execution_job'"));
        assertEquals("5", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_execution_job' "
                        + "AND column_name IN ('status', 'payload_ciphertext', "
                        + "'result_ciphertext', 'lease_owner', 'lease_until')"));
        assertEquals("1", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_execution_job' "
                        + "AND index_name = 'idx_yc_execution_job_due' "
                        + "AND seq_in_index = 1"));
    }

    private static void assertCallbackDeliveryTableExists(String schema) throws SQLException {
        assertEquals("1", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_callback_delivery'"));
        assertEquals("3", scalar(schema,
                "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_callback_delivery' "
                        + "AND index_name IN ('uk_yc_callback_delivery_exec_event', "
                        + "'uk_yc_callback_delivery_key', 'idx_yc_callback_delivery_due')"));
        assertEquals("3", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.table_constraints "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_callback_delivery' "
                        + "AND constraint_name IN ('chk_yc_callback_delivery_status', "
                        + "'chk_yc_callback_delivery_source', "
                        + "'chk_yc_callback_delivery_attempts')"));
    }

    private static void assertRetentionIndexes(String schema) throws SQLException {
        assertVisibleIndexColumns(schema, "yc_exec_log", "idx_yc_exec_log_retention",
                "end_time", "id");
        assertVisibleIndexColumns(schema, "yc_execution_job",
                "idx_yc_execution_job_retention",
                "status", "completed_at", "exec_id");
        assertVisibleIndexColumns(schema, "yc_callback_delivery",
                "idx_yc_callback_delivery_retention",
                "status", "completed_at", "delivery_id");
        assertTrue(indexColumns(schema, "yc_exec_step", "idx_yc_exec_step_retention").isEmpty(),
                "yc_exec_step must not have a retention candidate index");
    }

    private static void assertTraceWorkspaceIndex(String schema) throws SQLException {
        assertVisibleIndexColumns(schema, "yc_exec_log",
                "idx_yc_exec_log_trace_workspace",
                "start_time", "success", "trace_status", "duration_ms");
    }

    private static void assertArchiveTablesExist(String schema) throws SQLException {
        assertEquals("5", scalar(schema,
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name IN ('yc_exec_step_archive', "
                        + "'yc_execution_job_archive', 'yc_callback_delivery_archive', "
                        + "'yc_exec_log_archive', 'yc_audit_log_archive')"));
        for (String table : List.of(
                "yc_exec_step_archive",
                "yc_execution_job_archive",
                "yc_callback_delivery_archive",
                "yc_exec_log_archive")) {
            assertEquals(ARCHIVE_PARTITIONS, partitionBoundaries(schema, table),
                    table + " partition boundaries");
        }
        assertEquals(List.of("p_history:2026-12-01", "p_202612:2027-01-01",
                "p_202701:2027-02-01", "p_202702:2027-03-01", "p_future:maxvalue"),
                partitionBoundaries(schema, "yc_audit_log_archive"));
        assertUniqueIndexColumns(schema, "yc_audit_log_archive", "PRIMARY", "id", "terminal_at");
        assertVisibleIndexColumns(schema, "yc_audit_log", "idx_yc_audit_tenant_time", "tenant_id", "create_time", "id");
        assertVisibleIndexColumns(schema, "yc_audit_log_archive", "idx_yc_audit_archive_tenant_time", "tenant_id", "terminal_at", "id");

        assertUniqueIndexColumns(schema, "yc_exec_step_archive",
                "uk_yc_exec_step_archive_sequence",
                "exec_id", "step_order", "terminal_at");
        assertUniqueIndexColumns(schema, "yc_execution_job_archive",
                "uk_yc_execution_job_archive_trace", "trace_id", "terminal_at");
        assertUniqueIndexColumns(schema, "yc_execution_job_archive",
                "uk_yc_execution_job_archive_dedup", "dedup_key", "terminal_at");
        assertUniqueIndexColumns(schema, "yc_callback_delivery_archive",
                "uk_yc_callback_delivery_archive_exec_event",
                "exec_id", "event_type", "terminal_at");
        assertUniqueIndexColumns(schema, "yc_callback_delivery_archive",
                "uk_yc_callback_delivery_archive_key", "delivery_key", "terminal_at");
        assertUniqueIndexColumns(schema, "yc_exec_log_archive",
                "uk_yc_exec_log_archive_trace", "trace_id", "terminal_at");

        assertArchiveStatusCheck(schema);

        String generationExpression = scalar(schema,
                "SELECT generation_expression FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_exec_log_archive' "
                        + "AND column_name = 'unfinished_flag'");
        assertEquals("successisnullandtrace_statusin'pending','running'",
                normalizeExpression(generationExpression));
    }

    private static void assertIndexColumns(String schema, String table, String index,
                                           String... expectedColumns) throws SQLException {
        assertEquals(List.of(expectedColumns), indexColumns(schema, table, index),
                table + "." + index + " columns");
    }

    private static void assertVisibleIndexColumns(String schema, String table, String index,
                                                  String... expectedColumns)
            throws SQLException {
        List<String> expectedParts = new ArrayList<>();
        for (String column : expectedColumns) {
            expectedParts.add(column + ":YES");
        }
        assertEquals(expectedParts, visibleIndexColumns(schema, table, index),
                table + "." + index + " visible columns");
    }

    private static void assertArchiveStatusCheck(String schema) throws SQLException {
        String sql = "SELECT tc.enforced, cc.check_clause "
                + "FROM information_schema.table_constraints tc "
                + "JOIN information_schema.check_constraints cc "
                + "ON tc.constraint_schema = cc.constraint_schema "
                + "AND tc.constraint_catalog = cc.constraint_catalog "
                + "AND tc.constraint_name = cc.constraint_name "
                + "WHERE tc.table_schema = DATABASE() "
                + "AND tc.table_name = 'yc_execution_job_archive' "
                + "AND tc.constraint_type = 'CHECK' "
                + "AND tc.constraint_name = 'chk_yc_execution_job_archive_status'";
        try (Connection connection = connect(schema);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next(), "Missing archive status CHECK");
            assertEquals("YES", result.getString(1),
                    "Archive status CHECK must be enforced");
            assertEquals("statusin'queued','running','succeeded','failed',"
                            + "'indeterminate','cancelled'",
                    normalizeExpression(result.getString(2)),
                    "Archive status CHECK clause");
            assertFalse(result.next(), "Duplicate archive status CHECK metadata");
        }
    }

    private static void assertUniqueIndexColumns(String schema, String table, String index,
                                                 String... expectedColumns)
            throws SQLException {
        assertIndexColumns(schema, table, index, expectedColumns);
        assertEquals("0", scalar(schema,
                "SELECT MAX(non_unique) FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = '" + table + "' "
                        + "AND index_name = '" + index + "'"),
                table + "." + index + " must be unique");
    }

    private static List<String> indexColumns(String schema, String table, String index)
            throws SQLException {
        return strings(schema,
                "SELECT column_name FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = '" + table + "' "
                        + "AND index_name = '" + index + "' "
                        + "ORDER BY seq_in_index");
    }

    private static List<String> visibleIndexColumns(String schema, String table, String index)
            throws SQLException {
        return strings(schema,
                "SELECT CONCAT(column_name, ':', is_visible) "
                        + "FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name = '" + table + "' "
                        + "AND index_name = '" + index + "' "
                        + "ORDER BY seq_in_index");
    }

    private static List<String> partitionBoundaries(String schema, String table)
            throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = connect(schema);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT partition_name, partition_description "
                             + "FROM information_schema.partitions "
                             + "WHERE table_schema = DATABASE() "
                             + "AND table_name = '" + table + "' "
                             + "ORDER BY partition_ordinal_position")) {
            while (result.next()) {
                rows.add(result.getString(1).toLowerCase(Locale.ROOT) + ":"
                        + result.getString(2).replace("'", "")
                        .toLowerCase(Locale.ROOT));
            }
        }
        return rows;
    }

    private static String normalizeExpression(String expression) {
        return expression.toLowerCase(Locale.ROOT)
                .replace("`", "")
                .replaceAll("_(?:utf8mb4|utf8|latin1|binary)", "")
                .replace("\\'", "'")
                .replaceAll("[()\\s]+", "");
    }

    private static String scalar(String schema, String sql) throws SQLException {
        try (Connection connection = connect(schema);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    private static List<String> strings(String schema, String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = connect(schema);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                rows.add(result.getString(1));
            }
        }
        return rows;
    }

    private static void execute(String schema, String sql) throws SQLException {
        try (Connection connection = connect(schema);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static Connection connect(String schema) throws SQLException {
        return DriverManager.getConnection(schemaUrl(schema), USER, PASSWORD);
    }

    private static String schemaUrl(String schema) {
        return ADMIN_URL + schema + OPTIONS;
    }

    private static void createSchema(String schema) throws SQLException {
        executeAdmin("CREATE DATABASE `" + schema + "` "
                + "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
    }

    private static void dropSchema(String schema) throws SQLException {
        executeAdmin("DROP DATABASE IF EXISTS `" + schema + "`");
    }

    private static void executeAdmin(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

}
