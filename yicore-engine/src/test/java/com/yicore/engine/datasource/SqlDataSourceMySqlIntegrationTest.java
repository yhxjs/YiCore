/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Starts an isolated, disposable server; never connects to the application's database. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class SqlDataSourceMySqlIntegrationTest {

    private static Path serverRoot;
    private static Process server;
    private static String jdbcUrl;

    @BeforeAll
    static void startMysql8() throws Exception {
        Path mysqld = locateMysqld();
        assertTrue(Files.isRegularFile(mysqld), "Set -Dyicore.test.mysqld to a MySQL 8 executable");
        serverRoot = Files.createTempDirectory("yicore-sql-budget-mysql8-").toRealPath();
        Path data = Files.createDirectory(serverRoot.resolve("data"));
        Path log = serverRoot.resolve("mysqld.log");
        Path basedir = mysqld.getParent().getParent();
        Process initialize = new ProcessBuilder(mysqld.toString(), "--no-defaults",
                "--initialize-insecure", "--basedir=" + basedir, "--datadir=" + data)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(initialize.waitFor(30, TimeUnit.SECONDS), "MySQL initialization timed out");
        assertEquals(0, initialize.exitValue(), () -> readLog(log));
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        server = new ProcessBuilder(mysqld.toString(), "--no-defaults", "--basedir=" + basedir,
                "--datadir=" + data, "--bind-address=127.0.0.1", "--port=" + port,
                "--socket=" + serverRoot.resolve("mysqld.sock"), "--mysqlx=0",
                "--skip-log-bin", "--pid-file=" + serverRoot.resolve("mysqld.pid"))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        jdbcUrl = "jdbc:mysql://127.0.0.1:" + port + "/?serverTimezone=UTC&characterEncoding=UTF-8";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            assertTrue(server.isAlive(), () -> readLog(log));
            try (Connection connection = connection(); Statement statement = connection.createStatement()) {
                try (ResultSet version = statement.executeQuery("SELECT VERSION()")) {
                    assertTrue(version.next());
                    assertTrue(version.getString(1).startsWith("8."));
                }
                statement.execute("CREATE DATABASE yicore_sql_budget_test CHARACTER SET utf8mb4");
                statement.execute("USE yicore_sql_budget_test");
                statement.execute("CREATE TABLE sql_budget_fixture (id INT, text_value LONGTEXT, binary_value LONGBLOB)");
                statement.execute("INSERT INTO sql_budget_fixture VALUES (1, REPEAT('x', 4096), REPEAT('x', 4096)),"
                        + "(2, REPEAT('y', 4096), REPEAT('y', 4096)), (3, 'small', 'small')");
                jdbcUrl = jdbcUrl.replace("/?", "/yicore_sql_budget_test?");
                return;
            } catch (SQLException failure) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("MySQL startup timed out: " + readLog(log));
    }

    @AfterAll
    static void stopMysql8() throws Exception {
        if (server != null) {
            try (Connection connection = connection(); Statement statement = connection.createStatement()) {
                statement.execute("SHUTDOWN");
            } catch (SQLException ignored) {
                // MySQL closes this connection as the isolated server shuts down.
            }
            if (!server.waitFor(5, TimeUnit.SECONDS)) {
                server.destroyForcibly();
                server.waitFor(5, TimeUnit.SECONDS);
            }
        }
        if (serverRoot != null) {
            try (var paths = Files.walk(serverRoot)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void connectorActuallyUsesStreamingAndPreservesRowsAndBinaryResults() throws Exception {
        ObservedJdbcTemplate jdbc = new ObservedJdbcTemplate();
        SqlDataSourceHandler handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
        assertEquals(List.of(Map.of("v", "中😀")), handler.fetch("{\"sql\":\"select '中😀' as v\",\"maxColumnBytes\":7}", Map.of(), 5_000));
        jdbc.assertClosedStreamingResult();
        assertArrayEquals(new byte[]{-128, 127}, (byte[]) ((Map<?, ?>) ((List<?>) handler.fetch(
                "{\"sql\":\"select X'807F' as v\",\"maxColumnBytes\":2,\"maxResultBytes\":18}", Map.of(), 5_000)).getFirst()).get("v"));
        jdbc.assertClosedStreamingResult();
        assertEquals(List.of(Map.of("n", 7L)), handler.fetch("{\"sql\":\"select 7 as n\"}", Map.of(), 5_000));
        jdbc.assertClosedStreamingResult();
    }

    @Test
    void longTextAndBlobExceedColumnBudgetAndAllJdbcResourcesClose() throws Exception {
        for (String column : List.of("text_value", "binary_value")) {
            ObservedJdbcTemplate jdbc = new ObservedJdbcTemplate();
            SqlDataSourceHandler handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
            ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                    () -> handler.fetch("{\"sql\":\"select " + column
                            + " from sql_budget_fixture order by id\",\"maxColumnBytes\":64}", Map.of(), 5_000));
            assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
            assertFalse(failure.retryable());
            assertEquals("SQL data source column byte limit exceeded", failure.getCause().getMessage());
            jdbc.assertClosedStreamingResult();
        }
    }

    @Test
    void expressionLikeParameterValuesRemainLiteralData() throws Exception {
        ObservedJdbcTemplate jdbc = new ObservedJdbcTemplate();
        var handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
        for (String value : List.of("@java.lang.Integer@parseInt('42')",
                "${@java.lang.Integer@parseInt('42')}", "' OR 1=1 --")) {
            assertEquals(List.of(Map.of("literal_value", value)), handler.fetch(
                    "{\"sql\":\"SELECT ${value} AS literal_value\"}", Map.of("value", value), 5_000));
            jdbc.assertClosedStreamingResult();
        }
    }

    @Test
    void rowAndTotalBudgetsRemainEnforcedByRealDriver() throws Exception {
        ObservedJdbcTemplate jdbc = new ObservedJdbcTemplate();
        SqlDataSourceHandler handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
        ComponentProcessingFailure rowFailure = assertThrows(ComponentProcessingFailure.class,
                () -> handler.fetch("{\"sql\":\"select id from sql_budget_fixture\",\"maxRows\":2}", Map.of(), 5_000));
        assertEquals("SQL data source row limit exceeded", rowFailure.getCause().getMessage());
        jdbc.assertClosedStreamingResult();
        ComponentProcessingFailure resultFailure = assertThrows(ComponentProcessingFailure.class,
                () -> handler.fetch("{\"sql\":\"select text_value from sql_budget_fixture\",\"maxResultBytes\":100}", Map.of(), 5_000));
        assertEquals("SQL data source result byte limit exceeded", resultFailure.getCause().getMessage());
        jdbc.assertClosedStreamingResult();
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, "root", "");
    }

    @Test
    void duplicateResultLabelsFailWithRealDriverEvenWithoutRows() throws Exception {
        var handler = new SqlDataSourceHandler(new ObjectMapper(), new ObservedJdbcTemplate());
        for (String sql : List.of("SELECT 1 AS id, 2 AS id", "SELECT 1 AS id, 2 AS ID", "SELECT 1 AS id, 2 AS id WHERE 1 = 0")) {
            var failure = assertThrows(ComponentProcessingFailure.class,
                    () -> handler.fetch(new ObjectMapper().writeValueAsString(Map.of("sql", sql)), Map.of(), 5000));
            assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
        }
        assertEquals(List.of(Map.of("source_id", 1L, "target_id", 2L)),
                handler.fetch("{\"sql\":\"SELECT 1 AS source_id, 2 AS target_id\"}", Map.of(), 5000));
    }

    @Test
    void quotedSystemSchemasAreRejectedWhileQuotedBusinessTablesRemainReadable() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl, "root", ""));
        var handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
        for (String sql : List.of("SELECT 1 FROM `mysql`.`user`",
                "WITH v AS (SELECT 1 FROM `sys`.`version`) SELECT * FROM v",
                "SELECT (SELECT COUNT(*) AS n FROM `mysql`.`user`) FROM sql_budget_fixture")) {
            String config = new ObjectMapper().writeValueAsString(Map.of("sql", sql));
            var failure = assertThrows(ComponentProcessingFailure.class, () -> handler.fetch(config, Map.of(), 5_000));
            assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
        }
        assertEquals(List.of(Map.of("n", 3L)), handler.fetch(
                "{\"sql\":\"SELECT COUNT(*) AS n FROM `yicore_sql_budget_test`.`sql_budget_fixture`\"}",
                Map.of(), 5_000));
    }

    @Test
    void cteWritesAreRejectedAndFixtureRowsRemainUnchanged() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl, "root", ""));
        var handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
        for (String sql : List.of(
                "WITH c AS (SELECT 1) UPDATE sql_budget_fixture SET id=99",
                "WITH c AS (SELECT 1) DELETE FROM sql_budget_fixture")) {
            String config = new ObjectMapper().writeValueAsString(Map.of("sql", sql));
            var failure = assertThrows(ComponentProcessingFailure.class, () -> handler.fetch(config, Map.of(), 5_000));
            assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
        }
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) AS n FROM sql_budget_fixture", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) AS n FROM sql_budget_fixture WHERE id=99", Integer.class));
        assertEquals(List.of(Map.of("n", 3L)), handler.fetch(
                "{\"sql\":\"WITH c AS (SELECT id FROM sql_budget_fixture) SELECT count(*) AS n FROM c\"}", Map.of(), 5_000));
    }

    private static Path locateMysqld() {
        String explicit = System.getProperty("yicore.test.mysqld");
        if (explicit != null) {
            return Path.of(explicit).toAbsolutePath();
        }
        String executable = System.getProperty("os.name").startsWith("Windows") ? "mysqld.exe" : "mysqld";
        for (String entry : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(entry).resolve(executable);
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath();
            }
        }
        return Path.of(executable).toAbsolutePath();
    }

    @Test
    void rejectedSqlLeavesAPooledPhysicalSessionUnchanged() throws Exception {
        // Suppress logical close, so every JdbcTemplate operation reuses one physical session.
        try (var pool = new org.springframework.jdbc.datasource.SingleConnectionDataSource(
                jdbcUrl, "root", "", true)) {
            JdbcTemplate jdbc = new JdbcTemplate(pool);
            jdbc.execute("SELECT LAST_INSERT_ID(7)");
            var handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);
            for (String sql : List.of("SELECT GET_LOCK('audit-session-marker', 0)",
                    "SELECT RELEASE_ALL_LOCKS()", "SELECT LAST_INSERT_ID(41)",
                    "SELECT @audit_marker := 41")) {
                String config = new ObjectMapper().writeValueAsString(Map.of("sql", sql));
                assertThrows(ComponentProcessingFailure.class, () -> handler.fetch(config, Map.of(), 5_000));
                assertEquals(7L, jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
                assertNull(jdbc.queryForObject("SELECT @audit_marker", Object.class));
                assertNull(jdbc.queryForObject("SELECT IS_USED_LOCK('audit-session-marker')", Long.class));
            }
            assertEquals(List.of(Map.of("n", 3L)), handler.fetch("{\"sql\":\"SELECT COUNT(*) AS n FROM sql_budget_fixture\"}", Map.of(), 5_000));
        }
    }



    private static String readLog(Path log) {
        try {
            return Files.exists(log) ? Files.readString(log) : "";
        } catch (IOException failure) {
            return failure.getMessage();
        }
    }

    private static final class ObservedJdbcTemplate extends JdbcTemplate {
        private ResultSet lastRows;
        private Statement lastStatement;
        private Connection lastConnection;

        private ObservedJdbcTemplate() {
            super(new DriverManagerDataSource(jdbcUrl, "root", ""));
        }

        @Override
        public <T> T query(String sql, PreparedStatementSetter setter, ResultSetExtractor<T> extractor) {
            return super.query(sql, setter, rows -> {
                lastRows = rows;
                lastStatement = rows.getStatement();
                lastConnection = lastStatement.getConnection();
                try {
                    Object rowStorage = rows.getClass().getMethod("getRows").invoke(rows);
                    assertEquals("ResultsetRowsStreaming", rowStorage.getClass().getSimpleName(),
                            "Connector/J must not buffer the complete result set");
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("Cannot inspect Connector/J row storage", failure);
                }
                return extractor.extractData(rows);
            });
        }

        private void assertClosedStreamingResult() throws SQLException {
            assertTrue(lastRows.isClosed());
            assertTrue(lastStatement.isClosed());
            assertTrue(lastConnection.isClosed());
        }
    }
}
