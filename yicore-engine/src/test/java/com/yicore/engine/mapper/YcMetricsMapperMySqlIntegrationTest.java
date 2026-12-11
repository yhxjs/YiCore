/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.yicore.engine.domain.dto.YcMetricsDurationBucket;
import com.yicore.engine.domain.dto.YcMetricsQueryDTO;
import com.yicore.engine.retention.DataRetentionProperties;
import com.yicore.engine.service.impl.YcMetricsServiceImpl;
import com.yicore.engine.util.DurationPercentileUtil;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class YcMetricsMapperMySqlIntegrationTest {

    private static final String SCHEMA = "yicore_metrics_test";
    private static final Instant WINDOW_START = Instant.now().truncatedTo(ChronoUnit.DAYS).minus(Duration.ofDays(1));
    private static final Date QUERY_START = Date.from(WINDOW_START.minusSeconds(1));
    private static final Date QUERY_END = Date.from(WINDOW_START.plus(Duration.ofDays(1)));

    private static Path serverRoot;
    private static Process server;
    private static String jdbcUrl;
    private static AnnotationConfigApplicationContext context;
    private static YcExecLogMapper execLogMapper;
    private static YcExecStepMapper execStepMapper;

    @BeforeAll
    static void startMysql8() throws Exception {
        Path mysqld = locateMysqld();
        Assumptions.assumeTrue(mysqld != null, "MySQL 8 mysqld is required");
        Assumptions.assumeTrue(isMysql8(mysqld), "MySQL 8 mysqld is required");

        serverRoot = Files.createTempDirectory("yicore-metrics-mysql8-").toRealPath();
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
            execute(connection, "CREATE DATABASE " + SCHEMA
                    + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            execute(connection, "USE " + SCHEMA);
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            execute(connection, Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql")));
        }
        jdbcUrl = jdbcUrl.replace("/mysql?", "/" + SCHEMA + "?");
        context = new AnnotationConfigApplicationContext(MetricsMapperTestConfiguration.class);
        execLogMapper = context.getBean(YcExecLogMapper.class);
        execStepMapper = context.getBean(YcExecStepMapper.class);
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
                assertTrue(server.waitFor(30, TimeUnit.SECONDS), "Temporary MySQL process did not exit");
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
    void nodeMetricsIndexCoversOwningChain() throws Exception {
        List<String> columns = new ArrayList<>();
        try (Connection connection = connection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT column_name FROM information_schema.statistics WHERE table_schema = DATABASE() "
                        + "AND table_name = 'yc_exec_step' AND index_name = 'idx_yc_exec_step_metrics' "
                        + "ORDER BY seq_in_index"); var result = statement.executeQuery()) {
            while (result.next()) columns.add(result.getString(1));
        }
        assertEquals(List.of("exec_id", "event_type", "node_id", "node_name", "node_type",
                "success", "duration_ms", "chain_code"), columns);
    }

    @Test
    void overviewDurationBucketsCoverTheFullTimeSeries() throws Exception {
        for (int index = 0; index < 12; index++) {
            insertLog(100 + index, "overview", index, (index + 1L) * 10);
        }

        var summary = DurationPercentileUtil.summarize(execLogMapper.selectDurationBuckets(
                QUERY_START, QUERY_END, "overview", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false)));

        assertEquals(12L, summary.population());
        assertEquals(60L, summary.p50());
        assertEquals(120L, summary.p95());
    }

    @Test
    void trendRowsMatchDatabaseBucketBounds() throws Exception {
        insertLog(990001, "trend-time-zone", 0, 10);
        YcMetricsQueryDTO query = new YcMetricsQueryDTO();
        query.setStartTime(Date.from(WINDOW_START));
        query.setEndTime(Date.from(WINDOW_START.plus(Duration.ofHours(1))));
        query.setChainName("trend-time-zone");
        query.setBucket("hour");

        var points = new YcMetricsServiceImpl(execLogMapper, execStepMapper,
                new DataRetentionProperties(), com.yicore.engine.security.ResourceAccessTestSupport.allowAll()).trend(query);

        assertEquals(1L, points.stream().mapToLong(point -> point.getTotalCount()).sum());
        assertEquals(WINDOW_START.atOffset(ZoneOffset.UTC).toLocalDate() + " 00:00 UTC", points.get(0).getBucketStart());
    }

    @Test
    void chainDurationBucketsKeepCountsForEveryChain() throws Exception {
        insertLogs(1000, "a-hot-chain", 12);
        insertLogs(1100, "b-later-chain", 3);
        insertLogs(1200, "c-last-chain", 1);

        List<YcMetricsDurationBucket> buckets = execLogMapper.selectChainDurationBuckets(
                QUERY_START, QUERY_END,
                List.of("a-hot-chain", "b-later-chain", "c-last-chain"),
                null, "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));

        Map<String, Long> counts = bucketCountsByGroup(buckets);
        assertEquals(Map.of("a-hot-chain", 12L, "b-later-chain", 3L, "c-last-chain", 1L), counts);
    }

    @Test
    void nodeDurationBucketsKeepCountsForEveryNode() throws Exception {
        insertSteps(2000, "a-hot-node", 12);
        insertSteps(2100, "b-later-node", 3);
        insertSteps(2200, "c-last-node", 1);

        List<String> keys = nodeKeys("node-sampling", "a-hot-node", "b-later-node", "c-last-node");
        List<YcMetricsDurationBucket> buckets = execStepMapper.selectNodeDurationBuckets(
                QUERY_START, QUERY_END, keys,
                null, "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));

        Map<String, Long> counts = bucketCountsByGroup(buckets);
        assertEquals(Map.of(keys.get(0), 12L, keys.get(1), 3L, keys.get(2), 1L), counts);
    }

    @Test
    void durationBucketsRetainPeriodicallySlowExecutions() throws Exception {
        insertLogs(3000, "skewed-chain", 40);
        insertSteps(4000, "skewed-node", 40);
        try (Connection connection = connection()) {
            execute(connection, "UPDATE yc_exec_log SET duration_ms = "
                    + "CASE WHEN MOD(id, 4) = 1 THEN 1000 ELSE 10 END "
                    + "WHERE id BETWEEN 3000 AND 3039");
            execute(connection, "UPDATE yc_exec_step SET duration_ms = "
                    + "CASE WHEN MOD(id, 4) = 1 THEN 1000 ELSE 10 END "
                    + "WHERE id BETWEEN 4000 AND 4039");
        }

        assertEquals(1000L, DurationPercentileUtil.summarize(execLogMapper.selectDurationBuckets(
                QUERY_START, QUERY_END, "skewed-chain", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).p95());
        assertEquals(1000L, DurationPercentileUtil.summarize(execLogMapper.selectChainDurationBuckets(
                QUERY_START, QUERY_END, List.of("skewed-chain"), null, "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).p95());
        assertEquals(1000L, DurationPercentileUtil.summarize(execStepMapper.selectNodeDurationBuckets(
                QUERY_START, QUERY_END, nodeKeys("node-sampling", "skewed-node"), null, "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).p95());
    }

    @Test
    void geometricBucketsApproximateSlowDurationsWithinOnePercent() throws Exception {
        insertLog(8000, "geometric-chain", 0, 1001);
        insertLog(8001, "geometric-chain", 1, 1010);

        var summary = DurationPercentileUtil.summarize(execLogMapper.selectDurationBuckets(
                QUERY_START, QUERY_END, "geometric-chain", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false)));

        assertEquals(2L, summary.population());
        assertTrue(Math.abs(summary.p50() - 1001) <= 6);
        assertTrue(Math.abs(summary.p95() - 1010) <= 6);
        assertTrue(summary.approximate());
    }

    @Test
    void nodeMetricsCountOnlyTerminalNodeEvents() throws Exception {
        insertLog(5000, "event-chain", 0, 100);
        insertStep(5001, 5000, "event-node", 1, "NODE_STARTED", null, 0, 0);
        insertStep(5002, 5000, "event-node", 2, "ATTEMPT_FINISHED", 1, 40, 0);
        insertStep(5003, 5000, "event-node", 3, "NODE_FAILED", 0, 100, 0);

        var rows = execStepMapper.selectNodeAgg(
                QUERY_START, QUERY_END, "event-chain", "debug", "failCount", 10, false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        assertEquals(1, rows.size());
        assertEquals(1L, rows.get(0).getTotalCount());
        assertEquals(1L, rows.get(0).getFailCount());
        assertEquals(100.0, rows.get(0).getAvgDurationMs());
        assertEquals(100L, DurationPercentileUtil.summarize(execStepMapper.selectNodeDurationBuckets(
                QUERY_START, QUERY_END, nodeKeys("event-chain", "event-node"), "event-chain", "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).p95());
    }

    @Test
    void nodeMetricsIncludeArchivedTerminalEvents() throws Exception {
        insertLog(6000, "archive-chain", 0, 200);
        insertStep(6001, 6000, "archive-node", 1, "NODE_FAILED", 0, 200, 0);
        copyStepToArchive(6001);
        try (Connection connection = connection()) {
            execute(connection, "DELETE FROM yc_exec_step WHERE id = 6001");
        }

        Date thirtyDayStart = Date.from(WINDOW_START.minus(Duration.ofDays(9)));
        Date thirtyDayEnd = Date.from(WINDOW_START.plus(Duration.ofDays(21)));
        var rows = execStepMapper.selectNodeAgg(
                thirtyDayStart, thirtyDayEnd, "archive-chain", "debug", "failCount", 10, true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        assertEquals(1, rows.size());
        assertEquals(1L, rows.get(0).getTotalCount());
        assertEquals(1L, rows.get(0).getFailCount());
        assertEquals(200L, DurationPercentileUtil.summarize(execStepMapper.selectNodeDurationBuckets(
                thirtyDayStart, thirtyDayEnd, nodeKeys("archive-chain", "archive-node"), "archive-chain", "debug", true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).p95());
    }

    @Test
    void nodeMetricsDoNotDoubleCountHotArchiveOverlap() throws Exception {
        insertLog(7000, "overlap-chain", 0, 300);
        insertStep(7001, 7000, "overlap-node", 1, "NODE_SUCCEEDED", 1, 300, 0);
        copyStepToArchive(7001);

        var rows = execStepMapper.selectNodeAgg(
                QUERY_START, QUERY_END, "overlap-chain", "debug", "failCount", 10, false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        assertEquals(1, rows.size());
        assertEquals(1L, rows.get(0).getTotalCount());
        assertEquals(1L, DurationPercentileUtil.summarize(execStepMapper.selectNodeDurationBuckets(
                QUERY_START, QUERY_END, nodeKeys("overlap-chain", "overlap-node"), "overlap-chain", "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).population());
    }

    @Test
    void nodeMetricsCombineHotAndArchivedCountsAndDurations() throws Exception {
        insertLog(9000, "mixed-chain", 0, 50);
        insertLog(9001, "mixed-chain", 1, 150);
        insertStep(9002, 9000, "mixed-node", 1, "NODE_SUCCEEDED", 1, 50, 0);
        insertStep(9003, 9001, "mixed-node", 1, "NODE_FAILED", 0, 150, 1);
        copyStepToArchive(9003);
        try (Connection connection = connection()) {
            execute(connection, "DELETE FROM yc_exec_step WHERE id = 9003");
        }

        var rows = execStepMapper.selectNodeAgg(
                QUERY_START, QUERY_END, "mixed-chain", "debug", "failCount", 10, false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        assertEquals(1, rows.size());
        assertEquals(2L, rows.get(0).getTotalCount());
        assertEquals(1L, rows.get(0).getFailCount());
        assertEquals(100.0, rows.get(0).getAvgDurationMs());

        var percentiles = DurationPercentileUtil.summarize(execStepMapper.selectNodeDurationBuckets(
                QUERY_START, QUERY_END, nodeKeys("mixed-chain", "mixed-node"), "mixed-chain", "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false)));
        assertEquals(2L, percentiles.population());
        assertEquals(150L, percentiles.p95());
    }

    @Test
    void nodeMetricsSeparateOwningChainsAcrossHotAndArchive() throws Exception {
        insertLog(10000, "shared-root", 0, 10);
        insertLog(10001, "shared-root", 1, 100);
        insertLog(10002, "shared-root", 2, 30);
        insertStep(10010, 10000, "shared-node", 1, "NODE_SUCCEEDED", 1, 10, 0);
        insertStep(10011, 10001, "shared-node", 1, "NODE_FAILED", 0, 100, 1);
        insertStep(10012, 10002, "shared-node", 1, "NODE_SUCCEEDED", 1, 30, 2);
        try (Connection connection = connection()) {
            execute(connection, "UPDATE yc_exec_step SET chain_code = 'owner-a', "
                    + "chain_version = '1', node_name = 'node-a' WHERE id IN (10010, 10012)");
            execute(connection, "UPDATE yc_exec_step SET chain_code = 'owner-b', "
                    + "chain_version = '1', node_name = 'node-b', node_type = 'SCRIPT' WHERE id = 10011");
            execute(connection, "UPDATE yc_exec_step SET chain_version = '2' WHERE id = 10012");
        }
        copyStepToArchive(10012);
        try (Connection connection = connection()) {
            execute(connection, "DELETE FROM yc_exec_step WHERE id = 10012");
        }

        for (boolean archiveFirst : List.of(false, true)) {
            var rows = execStepMapper.selectNodeAgg(
                    QUERY_START, QUERY_END, "shared-root", "debug", "failCount", 10, archiveFirst, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
            assertEquals(2, rows.size(), "Node IDs are local to their owning chain");
            var first = rows.stream().filter(row -> "node-a".equals(row.getNodeName())).findFirst().orElseThrow();
            var second = rows.stream().filter(row -> "node-b".equals(row.getNodeName())).findFirst().orElseThrow();
            assertEquals(2L, first.getTotalCount());
            assertEquals(0L, first.getFailCount());
            assertEquals(20.0, first.getAvgDurationMs());
            assertEquals(1L, second.getTotalCount());
            assertEquals(1L, second.getFailCount());
            assertEquals("SCRIPT", second.getNodeType());
            assertNotEquals(first.getNodeKey(), second.getNodeKey());
            var buckets = execStepMapper.selectNodeDurationBuckets(QUERY_START, QUERY_END,
                    List.of(first.getNodeKey(), second.getNodeKey()), "shared-root", "debug", archiveFirst, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
            assertEquals(30L, DurationPercentileUtil.summarize(buckets.stream()
                    .filter(bucket -> first.getNodeKey().equals(bucket.getGroupKey())).toList()).p95());
            assertEquals(100L, DurationPercentileUtil.summarize(buckets.stream()
                    .filter(bucket -> second.getNodeKey().equals(bucket.getGroupKey())).toList()).p95());
        }
    }



    @Test
    void nodeMetricsServicePreservesIdentityAndOrdersByFailures() throws Exception {
        insertLog(10200, "service-root", 0, 10);
        insertLog(10201, "service-root", 1, 900);
        insertStep(10210, 10200, "same-id", 1, "NODE_FAILED", 0, 10, 0);
        insertStep(10211, 10201, "same-id", 1, "NODE_SUCCEEDED", 1, 900, 1);
        try (Connection connection = connection()) {
            execute(connection, "UPDATE yc_exec_step SET chain_code = 'fast-failed' WHERE id = 10210");
            execute(connection, "UPDATE yc_exec_step SET chain_code = 'slow-successful' WHERE id = 10211");
        }
        YcMetricsQueryDTO query = new YcMetricsQueryDTO();
        query.setStartTime(QUERY_START);
        query.setEndTime(QUERY_END);
        query.setChainName("service-root");
        var service = new YcMetricsServiceImpl(execLogMapper, execStepMapper, new DataRetentionProperties(), com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        var rows = service.nodeTop(query);

        assertEquals(2, rows.size());
        assertEquals("fast-failed", rows.get(0).getChainCode());
        assertEquals("same-id", rows.get(0).getNodeId());
        assertEquals(100.0, rows.get(0).getFailRate());
        assertEquals(10L, rows.get(0).getP95DurationMs());
        assertEquals("slow-successful", rows.get(1).getChainCode());
        assertEquals("same-id", rows.get(1).getNodeId());
        assertEquals(0.0, rows.get(1).getFailRate());
        assertEquals(900L, rows.get(1).getP95DurationMs());

        query.setOrderBy("avgDuration");
        assertEquals("slow-successful", service.nodeTop(query).getFirst().getChainCode());
    }

    @Test
    void nodeMetricsKeepCaseSensitiveIdsSeparate() throws Exception {
        insertLog(10300, "case-root", 0, 10);
        insertLog(10301, "case-root", 1, 90);
        insertLog(10302, "case-root", 2, 180);
        insertStep(10310, 10300, "Node", 1, "NODE_SUCCEEDED", 1, 10, 0);
        insertStep(10311, 10301, "node", 1, "NODE_SUCCEEDED", 1, 90, 1);
        insertStep(10312, 10302, "node ", 1, "NODE_SUCCEEDED", 1, 180, 2);
        var rows = execStepMapper.selectNodeAgg(
                QUERY_START, QUERY_END, "case-root", "debug", "failCount", 10, false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        assertEquals(3, rows.size());
        var buckets = execStepMapper.selectNodeDurationBuckets(
                QUERY_START, QUERY_END, nodeKeys("case-root", "node"), "case-root", "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        assertEquals(1L, DurationPercentileUtil.summarize(buckets).population());
        assertEquals(90L, DurationPercentileUtil.summarize(buckets).p95());
    }

    @Test
    @EnabledIfSystemProperty(named = "yicore.metrics.capacity", matches = "true")
    void millionRowHistogramCapacity() throws Exception {
        try (Connection connection = connection()) {
            execute(connection, "CREATE TABLE capacity_digits (n INT PRIMARY KEY)");
            execute(connection, "INSERT INTO capacity_digits VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9)");
            execute(connection, """
                    INSERT INTO yc_exec_log (id, trace_id, chain_name, trace_status, execute_mode,
                                             success, start_time, end_time, duration_ms)
                    SELECT 10000000 + n, CONCAT('capacity-', n), 'capacity', 'COMPLETE', 'debug',
                           1, DATE_ADD('2026-09-01 00:00:00', INTERVAL MOD(n * 257, 2592000) SECOND),
                           DATE_ADD('2026-09-01 00:00:00', INTERVAL MOD(n * 257, 2592000) SECOND),
                           MOD(n, 5000)
                    FROM (
                      SELECT d0.n + 10*d1.n + 100*d2.n + 1000*d3.n + 10000*d4.n + 100000*d5.n AS n
                      FROM capacity_digits d0 CROSS JOIN capacity_digits d1 CROSS JOIN capacity_digits d2
                           CROSS JOIN capacity_digits d3 CROSS JOIN capacity_digits d4 CROSS JOIN capacity_digits d5
                    ) numbers
                    """);
            execute(connection, """
                    INSERT INTO yc_exec_step (id, exec_id, trace_id, step_order, node_id, node_name,
                                              node_type, event_type, success, start_time, end_time, duration_ms, chain_code)
                    SELECT id, id, trace_id, 1, 'capacity-node', 'capacity-node', 'ACTION',
                           'NODE_SUCCEEDED', 1, start_time, end_time, duration_ms, chain_name
                    FROM yc_exec_log WHERE chain_name = 'capacity'
                    """);
        }

        Date end = Date.from(Instant.parse("2026-10-01T00:00:00Z"));
        Map<Integer, Double> overviewHistogramMs = new HashMap<>();
        for (int days : List.of(1, 7, 30)) {
            Date start = Date.from(end.toInstant().minus(Duration.ofDays(days)));
            long began = System.nanoTime();
            long count = DurationPercentileUtil.summarize(execLogMapper.selectDurationBuckets(
                    start, end, "capacity", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).population();
            double elapsedMs = (System.nanoTime() - began) / 1_000_000.0;
            overviewHistogramMs.put(days, elapsedMs);
            System.out.printf("histogram %dd rows=%d elapsedMs=%.1f%n", days, count, elapsedMs);
            assertTrue(count > 0);
        }

        Date start = Date.from(end.toInstant().minus(Duration.ofDays(30)));
        long diskTablesBefore = diskTemporaryTables();
        explainNodeHistogram(start, end, "hot");
        long singleBegan = System.nanoTime();
        execLogMapper.selectDurationBuckets(start, end, "capacity", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        System.out.printf("histogram overview-30d elapsedMs=%.1f%n",
                (System.nanoTime() - singleBegan) / 1_000_000.0);
        singleBegan = System.nanoTime();
        execLogMapper.selectChainDurationBuckets(start, end,
                List.of("capacity"), "capacity", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
        System.out.printf("histogram chain-30d elapsedMs=%.1f%n",
                (System.nanoTime() - singleBegan) / 1_000_000.0);
        singleBegan = System.nanoTime();
        assertEquals(1_000_000L, DurationPercentileUtil.summarize(
                execStepMapper.selectNodeDurationBuckets(start, end,
                        nodeKeys("capacity", "capacity-node"), "capacity", "debug", true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).population());
        double nodeElapsedMs = (System.nanoTime() - singleBegan) / 1_000_000.0;
        System.out.printf("histogram node-30d elapsedMs=%.1f%n", nodeElapsedMs);
        singleBegan = System.nanoTime();
        assertEquals(1_000_000L, execStepMapper.selectNodeAgg(
                start, end, "capacity", "debug", "failCount", 10, true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false)).get(0).getTotalCount());
        double nodeAggregateMs = (System.nanoTime() - singleBegan) / 1_000_000.0;
        System.out.printf("node aggregation 30d elapsedMs=%.1f%n", nodeAggregateMs);
        double maxConcurrentMs = concurrentHistogramRefresh(start, end);

        try (Connection connection = connection()) {
            execute(connection, """
                    INSERT INTO yc_exec_step_archive (
                      id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                      event_type, success, start_time, end_time, duration_ms, terminal_at, chain_code)
                    SELECT id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                           event_type, success, start_time, end_time, duration_ms, end_time, chain_code
                    FROM yc_exec_step
                    WHERE id >= 10000000 AND end_time < '2026-09-17 00:00:00'
                    """);
            execute(connection, "DELETE FROM yc_exec_step "
                    + "WHERE id >= 10000000 AND end_time < '2026-09-17 00:00:00'");
        }
        double mixedExplainMs = explainNodeHistogram(start, end, "mixed-tier");
        singleBegan = System.nanoTime();
        assertEquals(1_000_000L, DurationPercentileUtil.summarize(
                execStepMapper.selectNodeDurationBuckets(start, end,
                        nodeKeys("capacity", "capacity-node"), "capacity", "debug", true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).population());
        double mixedNodeMs = (System.nanoTime() - singleBegan) / 1_000_000.0;
        System.out.printf("histogram node-30d mixed-tier elapsedMs=%.1f%n", mixedNodeMs);
        singleBegan = System.nanoTime();
        assertEquals(1_000_000L, execStepMapper.selectNodeAgg(
                start, end, "capacity", "debug", "failCount", 10, true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false)).get(0).getTotalCount());
        double mixedAggregateMs = (System.nanoTime() - singleBegan) / 1_000_000.0;
        System.out.printf("node aggregation 30d mixed-tier elapsedMs=%.1f%n", mixedAggregateMs);
        double mixedConcurrentMs = concurrentHistogramRefresh(start, end);

        Date archivedDayStart = Date.from(Instant.parse("2026-09-01T00:00:00Z"));
        Date archivedDayEnd = Date.from(Instant.parse("2026-09-02T00:00:00Z"));
        long expectedArchivedDayCount = DurationPercentileUtil.summarize(
                execLogMapper.selectDurationBuckets(
                        archivedDayStart, archivedDayEnd, "capacity", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).population();
        singleBegan = System.nanoTime();
        assertEquals(expectedArchivedDayCount, DurationPercentileUtil.summarize(
                execStepMapper.selectNodeDurationBuckets(archivedDayStart, archivedDayEnd,
                        nodeKeys("capacity", "capacity-node"), "capacity", "debug", false, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false))).population());
        double archivedDayMs = (System.nanoTime() - singleBegan) / 1_000_000.0;
        System.out.printf("histogram archived-1d elapsedMs=%.1f%n", archivedDayMs);

        System.out.printf("disk temporary tables created=%d%n",
                diskTemporaryTables() - diskTablesBefore);
        assertTrue(nodeElapsedMs < 8_000,
                () -> "30-day node histogram exceeded 8s: " + nodeElapsedMs + "ms");
        assertTrue(overviewHistogramMs.get(1) < 2_000,
                () -> "1-day overview histogram exceeded 2s: " + overviewHistogramMs.get(1) + "ms");
        assertTrue(overviewHistogramMs.get(7) < 5_000,
                () -> "7-day overview histogram exceeded 5s: " + overviewHistogramMs.get(7) + "ms");
        assertTrue(overviewHistogramMs.get(30) < 5_000,
                () -> "30-day overview histogram exceeded 5s: " + overviewHistogramMs.get(30) + "ms");
        assertTrue(nodeAggregateMs < 8_000,
                () -> "30-day node aggregation exceeded 8s: " + nodeAggregateMs + "ms");
        assertTrue(maxConcurrentMs < 18_000,
                "Four concurrent histogram refreshes exceeded 18s: " + maxConcurrentMs + "ms");
        assertTrue(mixedNodeMs < 10_000,
                () -> "30-day mixed-tier histogram exceeded 10s: " + mixedNodeMs + "ms");
        assertTrue(mixedExplainMs < 15_000,
                () -> "Cold mixed-tier histogram plan exceeded 15s: " + mixedExplainMs + "ms");
        assertTrue(mixedAggregateMs < 8_000,
                () -> "30-day mixed-tier aggregation exceeded 8s: " + mixedAggregateMs + "ms");
        assertTrue(mixedConcurrentMs < 18_000,
                "Four mixed-tier histogram refreshes exceeded 18s: " + mixedConcurrentMs + "ms");
        assertTrue(archivedDayMs < 2_000,
                () -> "Archived 1-day histogram exceeded 2s: " + archivedDayMs + "ms");
    }

    private static double concurrentHistogramRefresh(Date start, Date end) throws Exception {
        var pool = Executors.newFixedThreadPool(4);
        double maxConcurrentMs = 0;
        try {
            List<Callable<Double>> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> {
                    long began = System.nanoTime();
                    execLogMapper.selectDurationBuckets(start, end, "capacity", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
                    execLogMapper.selectChainDurationBuckets(start, end,
                            List.of("capacity"), "capacity", "debug", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
                    execStepMapper.selectNodeDurationBuckets(start, end,
                            nodeKeys("capacity", "capacity-node"), "capacity", "debug", true, new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false), new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false));
                    return (System.nanoTime() - began) / 1_000_000.0;
                });
            }
            for (var future : pool.invokeAll(tasks)) {
                double elapsedMs = future.get();
                maxConcurrentMs = Math.max(maxConcurrentMs, elapsedMs);
                System.out.printf("histogram concurrent-refresh elapsedMs=%.1f%n", elapsedMs);
            }
        } finally {
            pool.shutdownNow();
        }
        return maxConcurrentMs;
    }

    private static double explainNodeHistogram(Date start, Date end, String dataset) throws SQLException {
        SqlSessionFactory factory = context.getBean(SqlSessionFactory.class);
        MappedStatement mappedStatement = factory.getConfiguration().getMappedStatement(
                YcExecStepMapper.class.getName() + ".selectNodeDurationBuckets");
        Map<String, Object> parameters = Map.of(
                "startTime", start, "endTime", end,
                "nodeKeys", nodeKeys("capacity", "capacity-node"),
                "chainName", "capacity", "executeMode", "debug",
                "archiveFirst", true,
                "scope", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "metrics:read", 1L, false),
                "internalScope", new com.yicore.engine.security.ResourceAccessService.QueryScope(1L, true, "FLOW", "trace:internal:read", 1L, false));
        BoundSql boundSql = mappedStatement.getBoundSql(parameters);
        long began = System.nanoTime();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("EXPLAIN ANALYZE " + boundSql.getSql())) {
            new DefaultParameterHandler(mappedStatement, parameters, boundSql).setParameters(statement);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    System.out.println("node histogram " + dataset + " plan: " + rows.getString(1));
                }
            }
        }
        double elapsedMs = (System.nanoTime() - began) / 1_000_000.0;
        System.out.printf("node histogram %s explainMs=%.1f%n", dataset, elapsedMs);
        return elapsedMs;
    }

    private static long diskTemporaryTables() throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             var rows = statement.executeQuery("SHOW GLOBAL STATUS LIKE 'Created_tmp_disk_tables'")) {
            assertTrue(rows.next());
            return rows.getLong(2);
        }
    }

    private static Map<String, Long> bucketCountsByGroup(List<YcMetricsDurationBucket> buckets) {
        return buckets.stream().collect(Collectors.groupingBy(
                YcMetricsDurationBucket::getGroupKey,
                Collectors.summingLong(YcMetricsDurationBucket::getBucketCount)));
    }

    private static List<String> nodeKeys(String chainCode, String... nodeIds) throws SQLException {
        List<String> keys = new ArrayList<>();
        try (Connection connection = connection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT JSON_UNQUOTE(JSON_ARRAY(?, ?))")) {
            for (String nodeId : nodeIds) {
                statement.setString(1, chainCode);
                statement.setString(2, nodeId);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    keys.add(result.getString(1));
                }
            }
        }
        return keys;
    }

    private static void insertLogs(long firstId, String chainName, int count) throws SQLException {
        for (int index = 0; index < count; index++) {
            insertLog(firstId + index, chainName, index, index + 1L);
        }
    }

    private static void insertSteps(long firstId, String nodeKey, int count) throws SQLException {
        for (int index = 0; index < count; index++) {
            long id = firstId + index;
            insertLog(id, "node-sampling", index, index + 1L);
            insertStep(id, id, nodeKey, 1, "NODE_SUCCEEDED", 1, index + 1L, index);
        }
    }

    private static void insertStep(long id, long execId, String nodeKey, int stepOrder,
                                   String eventType, Integer success, long durationMs,
                                   int secondOffset) throws SQLException {
        try (Connection connection = connection(); PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO yc_exec_step (
                  id, exec_id, trace_id, step_order, node_id, node_name,
                  node_type, event_type, success, start_time, end_time, duration_ms, chain_code)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTION', ?, ?, ?, ?, ?, (SELECT chain_name FROM yc_exec_log WHERE id = ?))
                """)) {
            statement.setLong(1, id);
            statement.setLong(2, execId);
            statement.setString(3, "trace-" + execId);
            statement.setInt(4, stepOrder);
            statement.setString(5, nodeKey);
            statement.setString(6, nodeKey);
            statement.setString(7, eventType);
            if (success == null) {
                statement.setNull(8, Types.TINYINT);
            } else {
                statement.setInt(8, success);
            }
            Timestamp timestamp = Timestamp.from(WINDOW_START.plusSeconds(secondOffset));
            statement.setTimestamp(9, timestamp);
            statement.setTimestamp(10, timestamp);
            statement.setLong(11, durationMs);
            statement.setLong(12, execId);
            statement.executeUpdate();
        }
    }

    private static void copyStepToArchive(long id) throws SQLException {
        try (Connection connection = connection()) {
            execute(connection, """
                    INSERT INTO yc_exec_step_archive (
                      id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                      event_type, attempt, chain_code, chain_version, success, start_time, end_time, duration_ms, terminal_at)
                    SELECT id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                      event_type, attempt, chain_code, chain_version, success, start_time, end_time, duration_ms, end_time
                    FROM yc_exec_step WHERE id = %d
                    """.formatted(id));
        }
    }

    private static void insertLog(long id, String chainName, int secondOffset, long durationMs)
            throws SQLException {
        try (Connection connection = connection(); PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO yc_exec_log (
                  id, trace_id, chain_name, trace_status, execute_mode,
                  success, start_time, end_time, duration_ms
                ) VALUES (?, ?, ?, 'COMPLETE', 'debug', 1, ?, ?, ?)
                """)) {
            statement.setLong(1, id);
            statement.setString(2, "trace-" + id);
            statement.setString(3, chainName);
            Timestamp timestamp = Timestamp.from(WINDOW_START.plusSeconds(secondOffset));
            statement.setTimestamp(4, timestamp);
            statement.setTimestamp(5, timestamp);
            statement.setLong(6, durationMs);
            statement.executeUpdate();
        }
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, "root", "");
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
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

    private static boolean isMysql8(Path mysqld) throws IOException, InterruptedException {
        Process version = new ProcessBuilder(mysqld.toString(), "--version")
                .redirectErrorStream(true).start();
        String output = new String(version.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return version.waitFor() == 0 && output.contains("Ver 8.");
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

    @Configuration(proxyBeanMethods = false)
    static class MetricsMapperTestConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(jdbcUrl, "root", "");
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
            bean.setDataSource(dataSource);
            org.apache.ibatis.session.Configuration configuration =
                    new org.apache.ibatis.session.Configuration();
            configuration.setMapUnderscoreToCamelCase(true);
            bean.setConfiguration(configuration);
            bean.afterPropertiesSet();
            return Objects.requireNonNull(bean.getObject());
        }

        @Bean
        MapperFactoryBean<YcExecLogMapper> execLogMapper(SqlSessionFactory factory) {
            MapperFactoryBean<YcExecLogMapper> bean = new MapperFactoryBean<>(YcExecLogMapper.class);
            bean.setSqlSessionFactory(factory);
            return bean;
        }

        @Bean
        MapperFactoryBean<YcExecStepMapper> execStepMapper(SqlSessionFactory factory) {
            MapperFactoryBean<YcExecStepMapper> bean = new MapperFactoryBean<>(YcExecStepMapper.class);
            bean.setSqlSessionFactory(factory);
            return bean;
        }
    }
}
