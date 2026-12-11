/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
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
import static org.mockito.Mockito.mock;

/** Real MySQL 8 proof for script version-first insertion on the final schema. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class ScriptVersionMySqlIntegrationTest {
    private static final String SCHEMA = "yc_script_authoring_contract";
    private static Path serverRoot;
    private static Process server;
    private static String jdbcUrl;

    @BeforeAll
    static void startMysql8() throws Exception {
        Path mysqld = locateMysqld();
        Assumptions.assumeTrue(mysqld != null, "MySQL 8 mysqld is required");
        serverRoot = Files.createTempDirectory("yicore-script-mysql8-").toRealPath();
        Path data = Files.createDirectory(serverRoot.resolve("data"));
        Path log = serverRoot.resolve("mysqld.log");
        Path basedir = mysqld.getParent().getParent();
        Process initialize = new ProcessBuilder(mysqld.toString(), "--no-defaults", "--initialize-insecure",
                "--basedir=" + basedir, "--datadir=" + data)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertEquals(0, initialize.waitFor(), () -> readLog(log));
        int port = freePort();
        server = new ProcessBuilder(mysqld.toString(), "--no-defaults", "--basedir=" + basedir,
                "--datadir=" + data, "--bind-address=127.0.0.1", "--port=" + port,
                "--socket=" + serverRoot.resolve("mysqld.sock"), "--mysqlx=0",
                "--skip-log-bin", "--pid-file=" + serverRoot.resolve("mysqld.pid"))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        jdbcUrl = "jdbc:mysql://127.0.0.1:" + port + "/mysql?serverTimezone=UTC&allowMultiQueries=true";
        awaitServer(log);
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            assertTrue(statement.executeQuery("SELECT VERSION()").next());
            statement.execute("CREATE DATABASE " + SCHEMA
                    + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            statement.execute("USE " + SCHEMA);
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            statement.execute(Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/"
                            + "V1__current_schema.sql")));

            statement.execute("CREATE TRIGGER fail_rollback BEFORE INSERT ON yc_script FOR EACH ROW "
                    + "BEGIN IF NEW.script_code='rollback' THEN "
                    + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='forced rollback'; END IF; END");
        }
        jdbcUrl = jdbcUrl.replace("/mysql?", "/" + SCHEMA + "?");
    }

    @AfterAll
    static void stopMysql8() throws Exception {
        if (server != null) {
            try (Connection connection = connection(); Statement statement = connection.createStatement()) {
                statement.execute("SHUTDOWN");
            } catch (SQLException ignored) {
                // MySQL closes the session while shutting down.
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
    void createsAnExactDraftVersionAndRollsBackFailedCreation() throws Exception {
        SqlSessionFactory factory = mapperFactory();
        try (SqlSession session = factory.openSession(false)) {
            ScriptVersionService service = service(session);
            YcScriptVersion created = service.create(
                    "risk", "Risk", "groovy", "println('ok')", "alice");
            session.commit();
            assertEquals(1, created.getVersionNo());
        }
        assertEquals(1, count("yc_script", "script_code='risk'"));
        assertEquals(1, count("yc_script_version",
                "script_id=(SELECT id FROM yc_script WHERE script_code='risk')"));
        assertEquals(1, scalar("SELECT draft_version_no FROM yc_script WHERE script_code='risk'"));

        try (SqlSession session = factory.openSession(false)) {
            ScriptVersionService service = service(session);
            assertThrows(RuntimeException.class,
                    () -> service.create("rollback", "Rollback", "groovy",
                            "println('rollback')", "alice"));
            session.rollback();
        }
        assertEquals(0, count("yc_script", "script_code='rollback'"));
        assertEquals(0, count("yc_script_version",
                "script_id NOT IN (SELECT id FROM yc_script)"));
    }

    private static ScriptVersionService service(SqlSession session) {
        return new ScriptVersionServiceImpl(
                session.getMapper(YcScriptMapper.class),
                session.getMapper(YcScriptVersionMapper.class),
                (code, version, language, source) -> ScriptValidationOutcome.ok(),
                new com.fasterxml.jackson.databind.ObjectMapper(), mock(RegistryClusterSyncPublisherPort.class));
    }

    private static SqlSessionFactory mapperFactory() {
        javax.sql.DataSource dataSource = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                jdbcUrl, "root", "");
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment(
                "test", new JdbcTransactionFactory(), dataSource));
        configuration.addMapper(YcScriptMapper.class);
        configuration.addMapper(YcScriptVersionMapper.class);
        return new MybatisSqlSessionFactoryBuilder().build(configuration);
    }

    private static int count(String table, String where) {
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             var result = statement.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE " + where)) {
            result.next();
            return result.getInt(1);
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static int scalar(String sql) {
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             var result = statement.executeQuery(sql)) {
            result.next();
            return result.getInt(1);
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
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

    private static String readLog(Path log) {
        try {
            return Files.exists(log) ? Files.readString(log) : "";
        } catch (IOException failure) {
            return failure.getMessage();
        }
    }
}
