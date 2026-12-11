/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import com.yicore.engine.mapper.DataArchiveMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class DataArchiveMySqlIntegrationTest {

    private static final String SCHEMA = "yicore_archive_test";
    private static final Instant CUTOFF = Instant.parse("2026-07-01T00:00:00Z");
    private static final Instant ARCHIVED_AT = Instant.parse("2026-08-06T18:30:00Z");
    private static final String OLD = "2026-06-01 01:02:03";
    private static final String RECENT = "2026-07-31 01:02:03";
    private static final Pattern ARCHIVE_PARTITION =
            Pattern.compile("p_(history|future|[0-9]{6})");

    private static Path serverRoot;
    private static Process server;
    private static String jdbcUrl;
    private static AnnotationConfigApplicationContext context;
    private static DataArchiveBatchService archiveService;
    private static DataArchiveMapper mapper;
    private static TransactionTemplate transactions;

    @BeforeAll
    static void startMysql8() throws Exception {
        Path mysqld = locateMysqld();
        Assumptions.assumeTrue(mysqld != null, "MySQL 8 mysqld is required");

        serverRoot = Files.createTempDirectory("yicore-archive-mysql8-").toRealPath();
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
        context = new AnnotationConfigApplicationContext(ArchiveTestConfiguration.class);
        archiveService = context.getBean(DataArchiveBatchService.class);
        mapper = context.getBean(DataArchiveMapper.class);
        transactions = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
    }

    @AfterAll
    static void stopMysql8() throws Exception {
        if (context != null) {
            context.close();
        }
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
    void archivesOnlyEligibleRowsAndPreservesEveryStoredColumn() throws Exception {
        insertLog(11, "COMPLETE", "1", OLD);
        insertLog(12, "COMPLETE", "1", RECENT);
        insertLog(13, "RUNNING", "NULL", null);
        insertLog(61, "INCOMPLETE", "0", OLD);
        insertStep(11, 11, "detail:11", "context:11");
        insertStep(12, 12, "detail:12", "context:12");
        insertStep(13, 13, "detail:13", "context:13");

        insertCallback(51, "DELIVERED", OLD, null, null);
        insertCallback(52, "DEAD_LETTER", OLD, null, null);
        insertCallback(53, "PENDING", null, null, null);
        insertCallback(54, "IN_FLIGHT", null, null, null);
        insertCallback(55, "DELIVERED", OLD, "lease-55", OLD);

        insertJob(41, "SUCCEEDED", OLD, null, null);
        insertJob(42, "FAILED", OLD, null, null);
        insertJob(43, "INDETERMINATE", OLD, null, null);
        insertJob(44, "CANCELLED", OLD, null, null);
        insertJob(45, "QUEUED", null, null, null);
        insertJob(46, "RUNNING", null, null, null);
        insertJob(47, "SUCCEEDED", OLD, "lease-47", OLD);

        Map<String, String> step = snapshot("yc_exec_step", "id = 11");
        Map<String, String> callback = snapshot("yc_callback_delivery", "delivery_id = 51");
        Map<String, String> job = snapshot("yc_execution_job", "exec_id = 41");
        Map<String, String> log = snapshot("yc_exec_log", "id = 11");

        assertEquals(new DataArchiveBatchResult(1, 1), archiveService.archiveOneBatch(
                DataRetentionDataset.EXEC_STEP, CUTOFF, ARCHIVED_AT, 500));
        assertArchiveMatches(step, "yc_exec_step_archive", "id = 11");
        assertEquals(0, count("SELECT COUNT(*) FROM yc_exec_step WHERE id = 11"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_exec_step WHERE id = 12"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_exec_step WHERE id = 13"));

        assertEquals(new DataArchiveBatchResult(2, 2), archiveService.archiveOneBatch(
                DataRetentionDataset.CALLBACK_DELIVERY, CUTOFF, ARCHIVED_AT, 500));
        assertArchiveMatches(callback, "yc_callback_delivery_archive", "delivery_id = 51");
        assertEquals("cipher:callback:51", text(
                "SELECT payload_ciphertext FROM yc_callback_delivery_archive WHERE delivery_id = 51"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_callback_delivery WHERE delivery_id = 53"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_callback_delivery WHERE delivery_id = 54"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_callback_delivery WHERE delivery_id = 55"));

        assertEquals(new DataArchiveBatchResult(4, 4), archiveService.archiveOneBatch(
                DataRetentionDataset.EXECUTION_JOB, CUTOFF, ARCHIVED_AT, 500));
        assertArchiveMatches(job, "yc_execution_job_archive", "exec_id = 41");
        assertEquals("cipher:job:41", text(
                "SELECT payload_ciphertext FROM yc_execution_job_archive WHERE exec_id = 41"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_execution_job WHERE exec_id = 45"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_execution_job WHERE exec_id = 46"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_execution_job WHERE exec_id = 47"));

        assertEquals(new DataArchiveBatchResult(2, 2), archiveService.archiveOneBatch(
                DataRetentionDataset.EXEC_LOG, CUTOFF, ARCHIVED_AT, 500));
        assertArchiveMatches(log, "yc_exec_log_archive", "id = 11");
        assertEquals("0", text("SELECT unfinished_flag FROM yc_exec_log_archive WHERE id = 11"));
        assertEquals(0, count("SELECT COUNT(*) FROM yc_exec_log WHERE id = 11"));
        assertEquals(0, count("SELECT COUNT(*) FROM yc_exec_log WHERE id = 61"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_exec_log WHERE id = 12"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_exec_log WHERE id = 13"));
    }

    @Test
    void archivesAuditRowsWithinBatchAndCutoffWithoutLosingTenantOrDetails() throws Exception {
        clearAuditRows();
        insertAudit(701, OLD);
        insertAudit(702, OLD);
        insertAudit(703, "2026-07-01 00:00:00");
        insertAudit(704, RECENT);
        Map<String, String> first = snapshot("yc_audit_log", "id = 701");
        Map<String, String> second = snapshot("yc_audit_log", "id = 702");

        assertEquals(new DataArchiveBatchResult(1, 1), archiveService.archiveOneBatch(
                DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, 1));
        assertArchiveMatches(first, "yc_audit_log_archive", "id = 701");
        assertEquals(3, count("SELECT COUNT(*) FROM yc_audit_log"));
        assertEquals(new DataArchiveBatchResult(1, 1), archiveService.archiveOneBatch(
                DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, 1));
        assertArchiveMatches(second, "yc_audit_log_archive", "id = 702");
        assertEquals(DataArchiveBatchResult.EMPTY, archiveService.archiveOneBatch(
                DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, 1));
        assertEquals(2, count("SELECT COUNT(*) FROM yc_audit_log WHERE id IN (703, 704)"));
        assertEquals(2, count("SELECT COUNT(*) FROM yc_audit_log_archive WHERE tenant_id = 2"));
        assertEquals(0, count("SELECT COUNT(*) FROM yc_audit_log_archive WHERE terminal_at <> create_time"));
    }

    @Test
    void auditArchiveAndDeleteRowCountMismatchesRollBackBothTiers() throws Exception {
        for (String failingMethod : List.of("archiveAuditLogs", "deleteAuditLogs")) {
            clearAuditRows();
            insertAudit(711, OLD);
            DataArchiveMapper inconsistent = (DataArchiveMapper) Proxy.newProxyInstance(
                    DataArchiveMapper.class.getClassLoader(), new Class<?>[]{DataArchiveMapper.class},
                    (proxy, method, args) -> {
                        Object result;
                        try {
                            result = method.invoke(mapper, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                        return method.getName().equals(failingMethod) ? ((Integer) result) - 1 : result;
                    });
            var inconsistentService = new DataArchiveBatchService(inconsistent);

            assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(status ->
                    inconsistentService.archiveOneBatch(DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, 500)));
            assertEquals(1, count("SELECT COUNT(*) FROM yc_audit_log WHERE id = 711"));
            assertEquals(0, count("SELECT COUNT(*) FROM yc_audit_log_archive"));
        }
    }

    @Test
    void auditDeleteFailureRollsBackTheArchiveInsert() throws Exception {
        clearAuditRows();
        insertAudit(721, OLD);
        execute("CREATE TRIGGER reject_audit_delete BEFORE DELETE ON yc_audit_log "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'test audit delete failure'");
        try {
            assertThrows(RuntimeException.class, () -> archiveService.archiveOneBatch(
                    DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, 500));
        } finally {
            execute("DROP TRIGGER reject_audit_delete");
        }
        assertEquals(1, count("SELECT COUNT(*) FROM yc_audit_log WHERE id = 721"));
        assertEquals(0, count("SELECT COUNT(*) FROM yc_audit_log_archive"));
    }

    private static void clearAuditRows() throws SQLException {
        execute("DELETE FROM yc_audit_log");
        execute("DELETE FROM yc_audit_log_archive");
    }

    private static void insertAudit(long id, String createdAt) throws SQLException {
        execute("INSERT INTO yc_audit_log (id, actor_id, actor_name, action_code, resource_type, "
                + "resource_id, detail_json, tenant_id, create_time) VALUES ("
                + id + ", 1, 'admin', 'role:delete', 'ROLE', '100', '{\"revision\":1}', 2, '" + createdAt + "')");
    }

    @Test
    void rollsBackTheArchiveInsertWhenHotDeletionFails() throws Exception {
        insertLog(201, "COMPLETE", "1", OLD);
        insertStep(201, 201, "detail:201", "context:201");
        execute("CREATE TRIGGER reject_archive_step_delete BEFORE DELETE ON yc_exec_step "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'test delete failure'");

        try {
            assertThrows(RuntimeException.class, () -> archiveService.archiveOneBatch(
                    DataRetentionDataset.EXEC_STEP, CUTOFF, ARCHIVED_AT, 500));
        } finally {
            execute("DROP TRIGGER reject_archive_step_delete");
        }

        assertEquals(1, count("SELECT COUNT(*) FROM yc_exec_step WHERE id = 201"));
        assertEquals(0, count("SELECT COUNT(*) FROM yc_exec_step_archive WHERE id = 201"));
    }

    @Test
    void duplicateArchiveKeyFailsWithoutOverwritingOrCleaningTheHotRow() throws Exception {
        insertLog(301, "COMPLETE", "1", OLD);
        insertStep(301, 301, "detail:301", "context:301");
        execute("INSERT INTO yc_exec_step_archive "
                + "(id, exec_id, trace_id, step_order, attempt, detail_json, terminal_at, archived_at) "
                + "VALUES (301, 301, 'trace-301', 1, 1, 'original', '" + OLD
                + "', '2026-08-01 00:00:00')");

        assertThrows(RuntimeException.class, () -> archiveService.archiveOneBatch(
                DataRetentionDataset.EXEC_STEP, CUTOFF, ARCHIVED_AT, 500));

        assertEquals("original", text(
                "SELECT detail_json FROM yc_exec_step_archive WHERE id = 301"));
        assertEquals(1, count("SELECT COUNT(*) FROM yc_exec_step WHERE id = 301"));
    }

    @Test
    void skipLockedDoesNotReturnRowsAlreadyLockedByAnotherTransaction() throws Exception {
        insertLog(401, "COMPLETE", "1", OLD);
        insertLog(402, "COMPLETE", "1", OLD);
        insertStep(401, 401, "detail:401", "context:401");
        insertStep(402, 402, "detail:402", "context:402");

        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<Long>> first = executor.submit(() -> transactions.execute(status -> {
                List<Long> ids = mapper.lockExpiredExecutionSteps(CUTOFF, 1);
                firstLocked.countDown();
                assertTrue(await(releaseFirst));
                status.setRollbackOnly();
                return ids;
            }));
            assertTrue(firstLocked.await(5, TimeUnit.SECONDS));

            List<Long> second = Objects.requireNonNull(transactions.execute(status -> {
                List<Long> ids = mapper.lockExpiredExecutionSteps(CUTOFF, 1);
                status.setRollbackOnly();
                return ids;
            }));
            releaseFirst.countDown();
            List<Long> firstIds = first.get(5, TimeUnit.SECONDS);

            assertEquals(1, firstIds.size());
            assertTrue(second.isEmpty() || !Set.copyOf(firstIds).containsAll(second));
            if (!second.isEmpty()) {
                assertNotEquals(firstIds.get(0), second.get(0));
            }
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void prunesMonthlyPartitionAndRoutesFarFutureRowsToTheSafetyPartition() throws Exception {
        assertTrue(explainPartitions("SELECT * FROM yc_exec_log_archive "
                + "WHERE terminal_at >= '2026-09-01' "
                + "AND terminal_at < '2026-10-01'").contains("p_202609"));
        execute("""
                INSERT INTO yc_exec_log_archive (
                  id, trace_id, chain_name, trace_status, last_event_sequence,
                  execute_mode, callback_attempts, success, end_time, create_time,
                  terminal_at, archived_at
                ) VALUES (
                  9001, 'trace-future', 'future-chain', 'COMPLETE', 1,
                  'debug', 0, 1, '2030-01-01 00:00:00', '2030-01-01 00:00:00',
                  '2030-01-01 00:00:00', '2030-01-01 00:00:01'
                )
                """);

        assertEquals("p_future", partitionContainingArchiveId(9001L));
    }

    private static void insertLog(long id, String traceStatus, String success, String endTime)
            throws SQLException {
        String timestamp = endTime == null ? "NULL" : "'" + endTime + "'";
        execute("INSERT INTO yc_exec_log "
                + "(id, trace_id, chain_name, chain_version, trace_status, "
                + "last_event_sequence, execute_mode, callback_attempts, success, "
                + "start_time, end_time, create_time) VALUES ("
                + id + ", 'trace-" + id + "', 'chain-" + id + "', 'v1', '" + traceStatus
                + "', 7, 'debug', 2, " + success + ", '2026-05-31 01:02:03', "
                + timestamp + ", '2026-05-31 01:02:03')");
    }

    private static void insertStep(long id, long execId, String detail, String contextSnapshot)
            throws SQLException {
        execute("INSERT INTO yc_exec_step "
                + "(id, exec_id, trace_id, step_order, node_id, node_name, node_type, "
                + "event_type, attempt, chain_code, chain_version, detail_json, success, "
                + "error_msg, start_time, end_time, duration_ms, context_snapshot) VALUES ("
                + id + ", " + execId + ", 'trace-" + execId + "', 1, 'node-" + id
                + "', 'node-name', 'ACTION', 'FINISHED', 1, 'chain-code', 'v1', '" + detail
                + "', 1, NULL, '2026-05-31 01:02:03', '" + OLD
                + "', 1000, '" + contextSnapshot + "')");
    }

    private static void insertCallback(long id, String status, String completedAt,
                                       String leaseOwner, String leaseUntil) throws SQLException {
        execute("INSERT INTO yc_callback_delivery "
                + "(delivery_id, exec_id, trace_id, source, event_type, consumer_code, "
                + "callback_path, delivery_key, payload_ciphertext, status, attempt_count, "
                + "max_attempts, next_attempt_at, lease_owner, lease_until, completed_at, "
                + "create_time, update_time) VALUES ("
                + id + ", " + id + ", 'callback-trace-" + id + "', 'ASYNC', 'RESULT', "
                + "'consumer', '/callback', '" + digest(id) + "', 'cipher:callback:" + id
                + "', '" + status + "', 1, 3, '2026-05-31 01:02:03', "
                + nullableString(leaseOwner) + ", " + nullableTimestamp(leaseUntil) + ", "
                + nullableTimestamp(completedAt) + ", '2026-05-31 01:02:03', "
                + "'2026-05-31 01:02:03')");
    }

    private static void insertJob(long id, String status, String completedAt,
                                  String leaseOwner, String leaseUntil) throws SQLException {
        execute("INSERT INTO yc_execution_job "
                + "(exec_id, trace_id, consumer_code, chain_name, payload_ciphertext, status, "
                + "attempt_count, max_attempts, next_attempt_at, lease_owner, lease_until, "
                + "completed_at, create_time, update_time) VALUES ("
                + id + ", 'job-trace-" + id + "', 'consumer', 'job-chain', 'cipher:job:" + id
                + "', '" + status + "', 1, 3, '2026-05-31 01:02:03', "
                + nullableString(leaseOwner) + ", " + nullableTimestamp(leaseUntil) + ", "
                + nullableTimestamp(completedAt) + ", '2026-05-31 01:02:03', "
                + "'2026-05-31 01:02:03')");
    }

    private static String nullableString(String value) {
        return value == null ? "NULL" : "'" + value + "'";
    }

    private static String nullableTimestamp(String value) {
        return value == null ? "NULL" : "'" + value + "'";
    }

    private static String digest(long value) {
        return Long.toHexString(value).repeat(64).substring(0, 64);
    }

    private static Map<String, String> snapshot(String table, String condition) throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT * FROM " + table + " WHERE " + condition)) {
            assertTrue(rows.next(), () -> "expected source row in " + table);
            return row(rows);
        }
    }

    private static void assertArchiveMatches(
            Map<String, String> expected, String archiveTable, String condition) throws SQLException {
        Map<String, String> actual = snapshot(archiveTable, condition);
        actual.remove("terminal_at");
        actual.remove("archived_at");
        assertEquals(expected, actual);
    }

    private static Map<String, String> row(ResultSet rows) throws SQLException {
        ResultSetMetaData metadata = rows.getMetaData();
        Map<String, String> values = new LinkedHashMap<>();
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            values.put(metadata.getColumnLabel(index).toLowerCase(), rows.getString(index));
        }
        return values;
    }

    private static long count(String sql) throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private static String text(String sql) throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    private static String text(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    private static String explainPartitions(String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("EXPLAIN FORMAT=JSON " + sql)) {
            ResultSetMetaData metadata = rows.getMetaData();
            while (rows.next()) {
                for (int index = 1; index <= metadata.getColumnCount(); index++) {
                    String value = rows.getString(index);
                    if (value != null) {
                        values.add(value);
                    }
                }
            }
        }
        return String.join(",", values);
    }

    private static String partitionContainingArchiveId(long id) throws SQLException {
        List<String> partitions = new ArrayList<>();
        try (Connection connection = connection(); var statement = connection.prepareStatement("""
                SELECT partition_name
                FROM information_schema.partitions
                WHERE table_schema = DATABASE()
                  AND table_name = 'yc_exec_log_archive'
                  AND partition_name IS NOT NULL
                ORDER BY partition_ordinal_position
                """)) {
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String partition = rows.getString(1);
                    assertTrue(ARCHIVE_PARTITION.matcher(partition).matches(),
                            () -> "unexpected partition name: " + partition);
                    partitions.add(partition);
                }
            }
            for (String partition : partitions) {
                try (var query = connection.prepareStatement("SELECT COUNT(*) "
                        + "FROM yc_exec_log_archive PARTITION (" + partition + ") WHERE id = ?")) {
                    query.setLong(1, id);
                    try (ResultSet rows = query.executeQuery()) {
                        assertTrue(rows.next());
                        if (rows.getLong(1) == 1) {
                            return partition;
                        }
                    }
                }
            }
        }
        throw new AssertionError("archive row " + id + " was not found in a partition");
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = connection()) {
            execute(connection, sql);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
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
        String path = System.getenv("PATH");
        if (path != null) {
            for (String entry : path.split(java.io.File.pathSeparator)) {
                Path candidate = Path.of(entry).resolve(executable);
                if (Files.isRegularFile(candidate)) {
                    return candidate.toAbsolutePath();
                }
            }
        }
        return null;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for test transaction", failure);
        }
    }

    private static String readLog(Path log) {
        try {
            return Files.exists(log) ? Files.readString(log) : "";
        } catch (IOException failure) {
            return failure.getMessage();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class ArchiveTestConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(jdbcUrl, "root", "");
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
            bean.setDataSource(dataSource);
            bean.afterPropertiesSet();
            return Objects.requireNonNull(bean.getObject());
        }

        @Bean
        MapperFactoryBean<DataArchiveMapper> archiveMapper(SqlSessionFactory factory) {
            MapperFactoryBean<DataArchiveMapper> bean = new MapperFactoryBean<>(DataArchiveMapper.class);
            bean.setSqlSessionFactory(factory);
            return bean;
        }

        @Bean
        DataArchiveBatchService archiveService(DataArchiveMapper mapper) {
            return new DataArchiveBatchService(mapper);
        }
    }
}
