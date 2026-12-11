/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ArchivePartitionMaintenanceWorkerTest {

    /** 月中固定时刻：时区差异不会跨月，便于用默认 Asia/Shanghai 断言。 */
    private static final Instant NOW = Instant.parse("2026-09-15T03:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private DataRetentionProperties properties;
    private ArchivePartitionMaintenanceWorker worker;

    @BeforeEach
    void setUp() {
        properties = new DataRetentionProperties();
        worker = new ArchivePartitionMaintenanceWorker(
                jdbc, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void partitionNamesFollowV1SchemaTwoMonthsAhead() {
        assertEquals("p_202611", ArchivePartitionMaintenanceWorker.partitionNameFor(
                LocalDate.of(2026, 9, 15)));
        assertEquals("p_202612", ArchivePartitionMaintenanceWorker.partitionNameFor(
                LocalDate.of(2026, 10, 2)));
        assertEquals("p_202801", ArchivePartitionMaintenanceWorker.partitionNameFor(
                LocalDate.of(2027, 11, 2)));
        assertEquals("2026-12-01", ArchivePartitionMaintenanceWorker.upperBoundFor(
                LocalDate.of(2026, 9, 15)));
        assertEquals("2028-02-01", ArchivePartitionMaintenanceWorker.upperBoundFor(
                LocalDate.of(2027, 11, 2)));
    }

    @Test
    void alterSqlMatchesRangeColumnsStringBoundStyle() {
        String sql = ArchivePartitionMaintenanceWorker.alterSql(
                "yc_exec_step_archive", "p_202611", "2026-12-01");

        assertEquals(
                "ALTER TABLE `yc_exec_step_archive` REORGANIZE PARTITION `p_future` "
                        + "INTO (PARTITION `p_202611` VALUES LESS THAN ('2026-12-01'), "
                        + "PARTITION `p_future` VALUES LESS THAN (MAXVALUE))",
                sql);
    }

    @Test
    void createsMissingMonthlyPartitionForEveryArchiveTable() {
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenAnswer(invocation -> {
                    String table = (String) invocation.getArgument(2);
                    return "yc_execution_job_archive".equals(table)
                            ? partitionRows("p_history|2026-08-01", "p_202608|2026-09-01", "p_future|MAXVALUE")
                            : partitionRows("p_history|2026-08-01", "p_future|MAXVALUE");
                });

        assertEquals(19, worker.maintainPartitions());

        verify(jdbc).execute(
                ArchivePartitionMaintenanceWorker.alterSql(
                        "yc_exec_step_archive", "p_202608", "2026-09-01"));
        verify(jdbc).execute(
                ArchivePartitionMaintenanceWorker.alterSql(
                        "yc_execution_job_archive", "p_202611", "2026-12-01"));
        verify(jdbc).execute(
                ArchivePartitionMaintenanceWorker.alterSql(
                        "yc_callback_delivery_archive", "p_202611", "2026-12-01"));
        verify(jdbc).execute(
                ArchivePartitionMaintenanceWorker.alterSql(
                        "yc_exec_log_archive", "p_202611", "2026-12-01"));
        verify(jdbc).execute(
                ArchivePartitionMaintenanceWorker.alterSql(
                        "yc_audit_log_archive", "p_202611", "2026-12-01"));
    }

    @Test
    void fillsEveryMissingMonthAfterMaintenanceGap() {
        worker = new ArchivePartitionMaintenanceWorker(
                jdbc, properties, Clock.fixed(Instant.parse("2028-05-15T03:00:00Z"), ZoneOffset.UTC));
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows(
                        "p_history|2026-08-01", "p_202712|2028-01-01", "p_future|MAXVALUE"));

        assertEquals(35, worker.maintainPartitions());

        verify(jdbc).execute(ArchivePartitionMaintenanceWorker.alterSql(
                "yc_exec_step_archive", "p_202801", "2028-02-01"));
        verify(jdbc).execute(ArchivePartitionMaintenanceWorker.alterSql(
                "yc_exec_step_archive", "p_202807", "2028-08-01"));
        verify(jdbc, times(35)).execute(anyString());
    }

    @Test
    void existingMonthlyPartitionIsSkippedIdempotently() {
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows(
                        "p_history|2026-08-01", "p_202611|2026-12-01", "p_future|MAXVALUE"));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "'2026-02-30'", "'2026-08-15'", "MAXVALUE", "", "2026-08-01"})
    void invalidFiniteBoundaryNeverCreatesOrDropsPartitions(String boundary) {
        properties.setArchivePartitionRetentionMonths(1);
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(List.of(
                        Map.of("PARTITION_NAME", "p_history", "PARTITION_DESCRIPTION", "'2025-01-01'"),
                        Map.of("PARTITION_NAME", "p_202608", "PARTITION_DESCRIPTION", boundary),
                        Map.of("PARTITION_NAME", "p_future", "PARTITION_DESCRIPTION", "MAXVALUE")));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void missingDescriptionsNeverGuessesBoundaryFromNames() {
        properties.setArchivePartitionRetentionMonths(1);
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(List.of(Map.of("PARTITION_NAME", "p_202608"),
                        Map.of("PARTITION_NAME", "p_future")));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void futurePartitionWithoutFiniteBoundaryNeverGuessesTargetMonth() {
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows("p_future|MAXVALUE"));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void finiteRetentionDropsHistoryOnlyWhenItsEntireRangeHasExpired() {
        properties.setArchivePartitionRetentionMonths(1);
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows("p_history|'2026-08-01'",
                        "p_202611|'2026-12-01'", "p_future|MAXVALUE"));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, times(5)).execute(org.mockito.ArgumentMatchers.contains("DROP PARTITION `p_history`"));
        verify(jdbc, never()).execute(org.mockito.ArgumentMatchers.contains("`p_future`"));
    }

    @Test
    void finiteRetentionKeepsHistoryContainingTheCutoffMonth() {
        properties.setArchivePartitionRetentionMonths(1);
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows("p_history|'2026-09-01'",
                        "p_202611|'2026-12-01'", "p_future|MAXVALUE"));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void missingTableOrFuturePartitionSkipsWithoutAltering() {
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(List.of())
                .thenReturn(partitionRows("p_history|2026-08-01", "p_202608|2026-09-01"));

        assertEquals(0, worker.maintainPartitions());

        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void alterFailureIsLoggedAndSwallowedAndOtherTablesStillRun() {
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows("p_history|2026-08-01", "p_future|MAXVALUE"));
        doThrow(new RuntimeException("table locked"))
                .doNothing()
                .doThrow(new RuntimeException("table locked"))
                .doNothing()
                .when(jdbc).execute(anyString());

        assertEquals(12, worker.maintainPartitions());

        verify(jdbc, org.mockito.Mockito.times(15)).execute(anyString());
    }

    @Test
    void partitionMonthParsesMonthlyNamesOnly() {
        assertEquals(YearMonth.of(2025, 1), ArchivePartitionMaintenanceWorker.partitionMonth("p_202501"));
        assertEquals(YearMonth.of(2026, 12), ArchivePartitionMaintenanceWorker.partitionMonth("p_202612"));
        assertNull(ArchivePartitionMaintenanceWorker.partitionMonth("p_future"));
        assertNull(ArchivePartitionMaintenanceWorker.partitionMonth("p_history"));
        assertNull(ArchivePartitionMaintenanceWorker.partitionMonth("p_2025"));
        assertNull(ArchivePartitionMaintenanceWorker.partitionMonth("p_2025ab"));
        assertNull(ArchivePartitionMaintenanceWorker.partitionMonth(null));
    }

    @Test
    void dropPartitionSqlMatchesWhitelistedIdentifierStyle() {
        assertEquals("ALTER TABLE `yc_exec_step_archive` DROP PARTITION `p_202501`",
                ArchivePartitionMaintenanceWorker.dropPartitionSql("yc_exec_step_archive", "p_202501"));
    }

    @Test
    void retentionDisabledByDefaultDropsNothing() {
        // 默认 retentionMonths=0：只做建分区，绝不 DROP（README 永久归档承诺）
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows(
                        "p_history|2026-08-01", "p_202610|2026-11-01", "p_future|MAXVALUE"));

        assertEquals(5, worker.maintainPartitions());

        verify(jdbc, org.mockito.Mockito.times(5)).execute(anyString());
        verify(jdbc, never()).execute(org.mockito.ArgumentMatchers.contains("DROP PARTITION"));
    }

    @Test
    void retentionDropsPartitionsOlderThanCutoffAndKeepsOthers() {
        // NOW=2026-09-15、retention=12 → cutoff=2025-09：p_202508 删除，
        // p_202509（恰好等于 cutoff）与更近分区保留，p_future/p_history 永不触碰
        properties.setArchivePartitionRetentionMonths(12);
        when(jdbc.queryForObject(
                ArchivePartitionMaintenanceWorker.CURRENT_SCHEMA_SQL, String.class))
                .thenReturn("yicore");
        when(jdbc.queryForList(anyString(), any(Object.class), any(Object.class)))
                .thenReturn(partitionRows(
                        "p_history|2026-08-01", "p_202508|2025-09-01", "p_202509|2025-10-01",
                        "p_202608|2026-09-01", "p_202611|2026-12-01", "p_future|MAXVALUE"));

        worker.maintainPartitions();

        verify(jdbc).execute(ArchivePartitionMaintenanceWorker.dropPartitionSql(
                "yc_exec_step_archive", "p_202508"));
        verify(jdbc, never()).execute(org.mockito.ArgumentMatchers.contains("`p_202509`"));
        verify(jdbc, never()).execute(org.mockito.ArgumentMatchers.contains("`p_202608`"));
        verify(jdbc, never()).execute(org.mockito.ArgumentMatchers.contains("`p_future`"));
    }

    @Test
    void disabledRetentionRunsNoMaintenance() {
        properties.setEnabled(false);

        assertEquals(0, worker.maintainPartitions());

        verifyNoInteractions(jdbc);
    }

    private static List<Map<String, Object>> partitionRows(String... rows) {
        return java.util.Arrays.stream(rows)
                .map(row -> {
                    String[] parts = row.split("\\|", 2);
                    return Map.<String, Object>of(
                            "PARTITION_NAME", parts[0],
                            "PARTITION_DESCRIPTION", parts.length > 1 ? sqlDescription(parts[1]) : "MAXVALUE");
                })
                .toList();
    }

    private static String sqlDescription(String description) {
        // Existing fixtures use dates for readability; MySQL emits quoted SQL literals.
        return description.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
                ? "'" + description + "'" : description;
    }
}
