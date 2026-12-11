/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class ArchivePartitionMaintenanceMySqlIntegrationTest {

    private static final List<String> TABLES = List.of("yc_exec_step_archive",
            "yc_execution_job_archive", "yc_callback_delivery_archive", "yc_exec_log_archive", "yc_audit_log_archive");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2028-01-02T00:00:00Z"), ZoneOffset.UTC);
    private static Process server;
    private static Path serverRoot;
    private static String jdbcUrl;
    private JdbcTemplate jdbc;
    private DataRetentionProperties properties;
    private ArchivePartitionMaintenanceWorker worker;

    @BeforeAll
    static void startMysql8() throws Exception {
        String executable = System.getProperty("yicore.test.mysqld");
        Assumptions.assumeTrue(executable != null && Files.isRegularFile(Path.of(executable)),
                "Set yicore.test.mysqld to a MySQL 8 executable");
        Path mysqld = Path.of(executable).toAbsolutePath();
        Path basedir = mysqld.getParent().getParent();
        serverRoot = Files.createTempDirectory("yicore-partition-mysql8-").toRealPath();
        Path data = Files.createDirectory(serverRoot.resolve("data"));
        Path log = serverRoot.resolve("mysqld.log");
        Process initialize = new ProcessBuilder(mysqld.toString(), "--no-defaults",
                "--initialize-insecure", "--basedir=" + basedir, "--datadir=" + data)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(initialize.waitFor(60, TimeUnit.SECONDS), "MySQL initialization timed out");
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
        jdbcUrl = "jdbc:mysql://127.0.0.1:" + port + "/mysql?serverTimezone=UTC";
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        boolean ready = false;
        while (System.nanoTime() < deadline && server.isAlive()) {
            try (var connection = DriverManager.getConnection(jdbcUrl, "root", "")) {
                ready = connection.isValid(1);
                if (ready) {
                    break;
                }
            } catch (SQLException ignored) {
                Thread.sleep(100);
            }
        }
        assertTrue(ready, () -> readLog(log));
        JdbcTemplate setup = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl, "root", ""));
        assertTrue(setup.queryForObject("SELECT VERSION()", String.class).startsWith("8."));
        setup.execute("CREATE DATABASE yicore_partition_test");
        jdbcUrl = jdbcUrl.replace("/mysql?", "/yicore_partition_test?");
    }

    @AfterAll
    static void stopMysql8() throws Exception {
        if (server != null) {
            try (var connection = DriverManager.getConnection(jdbcUrl, "root", "");
                    var statement = connection.createStatement()) {
                statement.execute("SHUTDOWN");
            } catch (SQLException ignored) {
                // MySQL closes its connection during shutdown.
            }
            if (!server.waitFor(5, TimeUnit.SECONDS)) {
                server.destroyForcibly();
                server.waitFor(5, TimeUnit.SECONDS);
            }
        }
        // Keep the isolated data directory and log for failed-test diagnostics.
    }

    @BeforeEach
    void createArchiveTables() {
        jdbc = spy(new JdbcTemplate(new DriverManagerDataSource(jdbcUrl, "root", "")));
        for (String table : TABLES) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
            jdbc.execute("CREATE TABLE " + table + " (terminal_at DATETIME(6) NOT NULL, id BIGINT NOT NULL, "
                    + "PRIMARY KEY(terminal_at,id)) PARTITION BY RANGE COLUMNS(terminal_at) "
                    + "(PARTITION p_history VALUES LESS THAN ('2026-08-01'), "
                    + "PARTITION p_202608 VALUES LESS THAN ('2026-09-01'), "
                    + "PARTITION p_future VALUES LESS THAN (MAXVALUE))");
            jdbc.update("INSERT INTO " + table
                    + " VALUES ('2026-07-15',1),('2026-09-15',2),('2027-10-15',3),('2028-04-15',4)");
        }
        properties = new DataRetentionProperties();
        worker = new ArchivePartitionMaintenanceWorker(jdbc, properties, CLOCK);
        clearInvocations(jdbc);
    }

    @Test
    void quotedMysqlMetadataCatchesUpEveryMonthAndSecondRunIssuesNoDdl() {
        assertEquals("'2026-08-01'", jdbc.queryForObject(
                "SELECT PARTITION_DESCRIPTION FROM information_schema.PARTITIONS "
                        + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=? AND PARTITION_NAME='p_history'",
                String.class, TABLES.getFirst()));

        assertEquals(95, worker.maintainPartitions());

        List<String> expected = new ArrayList<>(List.of("p_history", "p_202608"));
        for (YearMonth month = YearMonth.of(2026, 9); !month.isAfter(YearMonth.of(2028, 3));
                month = month.plusMonths(1)) {
            expected.add("p_" + month.toString().replace("-", ""));
        }
        expected.add("p_future");
        for (String table : TABLES) {
            assertEquals(expected, partitionNames(table));
            assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + table
                    + " PARTITION(p_202609)", Integer.class));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + table
                    + " PARTITION(p_future)", Integer.class));
        }
        clearInvocations(jdbc);

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void explicitFiniteRetentionExpiresHistoryButKeepsCutoffMonthAndFuture() {
        properties.setArchivePartitionRetentionMonths(3);

        assertEquals(95, worker.maintainPartitions());

        for (String table : TABLES) {
            assertEquals(List.of("p_202710", "p_202711", "p_202712", "p_202801",
                    "p_202802", "p_202803", "p_future"), partitionNames(table));
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
        }
        clearInvocations(jdbc);
        assertEquals(0, worker.maintainPartitions());
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void nonMonthlyBoundaryIsRejectedWithoutDdlOrRetentionDeletes() {
        for (String table : TABLES) {
            jdbc.execute("ALTER TABLE " + table + " REORGANIZE PARTITION p_202608,p_future INTO "
                    + "(PARTITION p_202608 VALUES LESS THAN ('2026-08-15'), "
                    + "PARTITION p_future VALUES LESS THAN (MAXVALUE))");
        }
        properties.setArchivePartitionRetentionMonths(3);
        clearInvocations(jdbc);

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
        for (String table : TABLES) {
            assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
        }
    }

    private List<String> partitionNames(String table) {
        return jdbc.queryForList("SELECT PARTITION_NAME FROM information_schema.PARTITIONS "
                + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=? ORDER BY PARTITION_ORDINAL_POSITION",
                String.class, table);
    }

    private static String readLog(Path path) {
        try {
            return Files.readString(path);
        } catch (java.io.IOException failure) {
            return failure.toString();
        }
    }
}
