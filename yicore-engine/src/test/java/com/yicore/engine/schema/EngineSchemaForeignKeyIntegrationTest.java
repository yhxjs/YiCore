/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.schema;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class EngineSchemaForeignKeyIntegrationTest {
    private static final String SCHEMA = "yicore_engine_schema";
    private static Path serverRoot;
    private static Process server;
    private static String jdbcUrl;

    @BeforeAll
    static void startMysql8() throws Exception {
        Path mysqld = locateMysqld();
        Assumptions.assumeTrue(mysqld != null, "MySQL 8 mysqld is required");
        serverRoot = Files.createTempDirectory("yicore-schema-mysql8-").toRealPath();
        Path data = Files.createDirectory(serverRoot.resolve("data"));
        Path log = serverRoot.resolve("mysqld.log");
        Path basedir = mysqld.getParent().getParent();
        Process initialize = new ProcessBuilder(mysqld.toString(), "--no-defaults",
                "--initialize-insecure", "--basedir=" + basedir, "--datadir=" + data)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertEquals(0, initialize.waitFor(), () -> readLog(log));

        int port = freePort();
        server = new ProcessBuilder(mysqld.toString(), "--no-defaults", "--basedir=" + basedir,
                "--datadir=" + data, "--bind-address=127.0.0.1", "--port=" + port,
                "--socket=" + serverRoot.resolve("mysqld.sock"), "--mysqlx=0",
                "--skip-log-bin", "--pid-file=" + serverRoot.resolve("mysqld.pid"))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        jdbcUrl = "jdbc:mysql://127.0.0.1:" + port
                + "/mysql?serverTimezone=UTC&allowMultiQueries=true";
        awaitServer(log);
        try (Connection connection = connection()) {
            assertTrue(text(connection, "SELECT VERSION()").startsWith("8."));
            execute(connection, "CREATE DATABASE " + SCHEMA
                    + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            execute(connection, "USE " + SCHEMA);
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            execute(connection, Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/"
                            + "V1__current_schema.sql")));
        }
        jdbcUrl = jdbcUrl.replace("/mysql?", "/" + SCHEMA + "?");
    }

    @AfterAll
    static void stopMysql8() throws Exception {
        if (server != null) {
            try (Connection connection = connection()) {
                execute(connection, "SHUTDOWN");
            } catch (SQLException ignored) {
                // MySQL closes the connection while shutting down.
            }
            if (!server.waitFor(5, TimeUnit.SECONDS)) {
                server.destroyForcibly();
                server.waitFor(5, TimeUnit.SECONDS);
            }
        }
        if (serverRoot != null && Files.exists(serverRoot)) {
            try (var paths = Files.walk(serverRoot)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException failure) {
                        throw new IllegalStateException(failure);
                    }
                });
            }
        }
    }

    @Test
    void rejectsMissingAndCrossResourcePointersButAcceptsOwnedExactVersions() throws Exception {
        try (Connection connection = connection()) {
            insertChainVersion(connection, 101, 1);
            insertChain(connection, 101, 1);
            insertChainVersion(connection, 102, 2);
            insertChain(connection, 102, 2);
            insertScriptVersion(connection, 201, 1);
            insertScript(connection, 201, 1);
            insertScriptVersion(connection, 202, 2);
            insertScript(connection, 202, 2);

            assertFails(connection, "UPDATE yc_chain SET draft_version_no=2 WHERE id=101");
            assertFails(connection, "UPDATE yc_chain SET published_version_no=99 WHERE id=101");
            assertFails(connection, "UPDATE yc_script SET draft_version_no=2 WHERE id=201");
            assertFails(connection, "UPDATE yc_script SET published_version_no=99 WHERE id=201");
            assertFails(connection, "INSERT INTO yc_chain (id,chain_name,ir_json,ir_schema_version,"
                    + "compiled_hash,draft_version_no,registry_revision) VALUES "
                    + "(103,'chain-103','{}','1.0','" + hash(0) + "',0,0)");

            insertChainVersion(connection, 101, 2);
            execute(connection, "UPDATE yc_chain SET draft_version_no=2,published_version_no=2 WHERE id=101");
            insertScriptVersion(connection, 201, 2);
            execute(connection, "UPDATE yc_script SET draft_version_no=2,published_version_no=2 WHERE id=201");

            assertEquals(2, number(connection,
                    "SELECT published_version_no FROM yc_chain WHERE id=101"));
            assertEquals(2, number(connection,
                    "SELECT published_version_no FROM yc_script WHERE id=201"));
        }
    }

    @Test
    void requiresVersionFirstWithoutLeavingOrphanRows() throws Exception {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            assertThrows(SQLException.class, () -> insertChain(connection, 111, 1));
            connection.rollback();
            assertThrows(SQLException.class, () -> insertScript(connection, 211, 1));
            connection.rollback();
            assertEquals(0, number(connection, "SELECT COUNT(*) FROM yc_chain WHERE id=111"));
            assertEquals(0, number(connection, "SELECT COUNT(*) FROM yc_script WHERE id=211"));
        }
    }

    private static void insertChainVersion(Connection connection, long owner, int version)
            throws SQLException {
        execute(connection, "INSERT INTO yc_chain_version "
                + "(id,chain_id,version_no,action,ir_json,ir_schema_version,compiled_hash) VALUES ("
                + (owner * 10 + version) + "," + owner + "," + version
                + ",'SAVE_DRAFT','{}','1.0','" + hash(version) + "')");
    }

    private static void insertChain(Connection connection, long id, int version)
            throws SQLException {
        execute(connection, "INSERT INTO yc_chain "
                + "(id,chain_name,ir_json,ir_schema_version,compiled_hash,draft_version_no,registry_revision) VALUES ("
                + id + ",'chain-" + id + "','{}','1.0','" + hash(version) + "'," + version + ",0)");
    }

    private static void insertScriptVersion(Connection connection, long owner, int version)
            throws SQLException {
        execute(connection, "INSERT INTO yc_script_version "
                + "(id,script_id,version_no,action,language,source,source_hash,create_time) VALUES ("
                + (owner * 10 + version) + "," + owner + "," + version
                + ",'SAVE_DRAFT','groovy','return 1','" + hash(version) + "',CURRENT_TIMESTAMP)");
    }

    private static void insertScript(Connection connection, long id, int version)
            throws SQLException {
        execute(connection, "INSERT INTO yc_script "
                + "(id,script_code,language,script_data,source_hash,draft_version_no,registry_revision) VALUES ("
                + id + ",'script-" + id + "','groovy','return 1','"
                + hash(version) + "'," + version + ",0)");
    }

    private static void assertFails(Connection connection, String sql) {
        assertThrows(SQLException.class, () -> execute(connection, sql));
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int number(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            result.next();
            return result.getInt(1);
        }
    }

    private static String text(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, "root", "");
    }

    private static void awaitServer(Path log) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        SQLException last = null;
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new IllegalStateException("MySQL 8 exited during startup: " + readLog(log));
            }
            try (Connection ignored = connection()) {
                return;
            } catch (SQLException failure) {
                last = failure;
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("MySQL 8 did not start: " + readLog(log), last);
    }

    private static Path locateMysqld() {
        String explicit = System.getProperty("yicore.test.mysqld");
        if (explicit != null && Files.isRegularFile(Path.of(explicit))) {
            return Path.of(explicit).toAbsolutePath();
        }
        String executable = System.getProperty("os.name").startsWith("Windows")
                ? "mysqld.exe" : "mysqld";
        for (String entry : System.getenv("PATH").split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(entry).resolve(executable);
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath();
            }
        }
        return null;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String hash(int value) {
        return Integer.toHexString(value).repeat(64).substring(0, 64);
    }

    private static String readLog(Path log) {
        try {
            return Files.exists(log) ? Files.readString(log) : "";
        } catch (IOException failure) {
            return failure.getMessage();
        }
    }
}
