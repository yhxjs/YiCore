/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Monthly partition maintenance for the RANGE COLUMNS archive tables:
 * on the 2nd of each month it carves the month-after-next p_YYYYMM partition
 * out of p_future, two months before its first row can arrive, so writes never
 * fall into p_future. The run is idempotent (existing partitions are skipped),
 * failures are logged at ERROR and swallowed on purpose — a maintenance miss
 * must never break the main flow.
 */
public class ArchivePartitionMaintenanceWorker {

    private static final Logger log =
            LoggerFactory.getLogger(ArchivePartitionMaintenanceWorker.class);

    private static final String PARTITION_PREFIX = "p_";
    private static final String FUTURE_PARTITION = "p_future";
    private static final int MONTHS_AHEAD = 2;

    /** 固定白名单：分区维护不允许出现来自运行时输入的标识符。 */
    private static final List<String> ARCHIVE_TABLES = List.of(
            "yc_exec_step_archive",
            "yc_execution_job_archive",
            "yc_callback_delivery_archive",
            "yc_exec_log_archive",
            "yc_audit_log_archive");

    static final String CURRENT_SCHEMA_SQL = "SELECT DATABASE()";
    private static final String LIST_PARTITION_DETAILS_SQL =
            "SELECT PARTITION_NAME, PARTITION_DESCRIPTION FROM information_schema.PARTITIONS "
                    + "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?";

    private final JdbcTemplate jdbc;
    private final DataRetentionProperties properties;
    private final Clock clock;

    public ArchivePartitionMaintenanceWorker(
            JdbcTemplate jdbc,
            DataRetentionProperties properties,
            Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Scheduled(
            cron = "${yicore.data-retention.partition-cron:0 0 3 2 * *}",
            zone = "${yicore.data-retention.zone:Asia/Shanghai}",
            scheduler = "ycArchiveTaskScheduler")
    public int maintainPartitions() {
        if (!properties.isEnabled()) {
            return 0;
        }
        int created = 0;
        for (String table : ARCHIVE_TABLES) {
            created += ensurePartition(table);
        }
        dropExpiredPartitions();
        return created;
    }

    /**
     * 可选清理：{@code yicore.data-retention.archive-partition-retention-months} &gt; 0 时，
     * DROP 月份早于"当前月 - 保留月数"的 p_YYYYMM 分区。默认 0 = 关闭（永久保留）；
     * p_history 仅在其完整范围早于保留截止月时删除，p_future 永不删除。
     */
    private void dropExpiredPartitions() {
        int retentionMonths = properties.getArchivePartitionRetentionMonths();
        if (retentionMonths <= 0) {
            return;
        }
        YearMonth cutoff = YearMonth.from(today()).minusMonths(retentionMonths);
        for (String table : ARCHIVE_TABLES) {
            dropExpiredPartitions(table, cutoff);
        }
    }

    private void dropExpiredPartitions(String table, YearMonth cutoff) {
        try {
            int dropped = 0;
            for (PartitionInfo partition : existingPartitions(table)) {
                boolean eligible = "p_history".equals(partition.name())
                        || partitionMonth(partition.name()) != null;
                if (eligible && partition.upperBound() != null
                        && !partition.upperBound().isAfter(cutoff)) {
                    jdbc.execute(dropPartitionSql(table, partition.name()));
                    dropped++;
                }
            }
            if (dropped > 0) {
                log.info("archive partitions dropped table={} count={} cutoff={}",
                        table, dropped, cutoff);
            }
        } catch (RuntimeException failure) {
            log.error("archive partition cleanup failed table={}: {}",
                    table, failure.getMessage(), failure);
        }
    }

    private int ensurePartition(String table) {
        try {
            List<PartitionInfo> partitions = existingPartitions(table);
            if (partitions.isEmpty()) {
                log.warn("archive partition maintenance skipped, "
                        + "table missing or not partitioned table={}", table);
                return 0;
            }
            if (partitions.stream().noneMatch(partition -> FUTURE_PARTITION.equals(partition.name()))) {
                log.warn("archive partition maintenance skipped, "
                        + "p_future partition missing table={}", table);
                return 0;
            }
            YearMonth target = YearMonth.from(today()).plusMonths(MONTHS_AHEAD);
            YearMonth nextMonth = nextMonthToCreate(partitions);
            if (nextMonth == null) {
                log.warn("archive partition maintenance skipped, "
                        + "cannot determine p_future lower bound table={}", table);
                return 0;
            }
            int created = 0;
            while (!nextMonth.isAfter(target)) {
                String partitionName = partitionNameFor(nextMonth);
                String upperBound = nextMonth.plusMonths(1).atDay(1).toString();
                jdbc.execute(alterSql(table, partitionName, upperBound));
                log.info("archive partition created table={} partition={} upperBound={}",
                        table, partitionName, upperBound);
                created++;
                nextMonth = nextMonth.plusMonths(1);
            }
            return created;
        } catch (RuntimeException failure) {
            log.error("archive partition maintenance failed table={}: {}",
                    table, failure.getMessage(), failure);
            return 0;
        }
    }

    private List<PartitionInfo> existingPartitions(String table) {
        String schema = jdbc.queryForObject(CURRENT_SCHEMA_SQL, String.class);
        if (schema == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                LIST_PARTITION_DETAILS_SQL, schema, table);
        return rows.stream()
                .map(row -> {
                    String name = stringValue(row.get("PARTITION_NAME"));
                    String description = stringValue(row.get("PARTITION_DESCRIPTION"));
                    if (FUTURE_PARTITION.equals(name)) {
                        if (!"MAXVALUE".equalsIgnoreCase(description)) {
                            throw new IllegalStateException("Invalid p_future boundary: " + description);
                        }
                        return new PartitionInfo(name, null);
                    }
                    if (name == null) {
                        throw new IllegalStateException("Missing partition name");
                    }
                    return new PartitionInfo(name, parsePartitionUpperBound(description));
                })
                .toList();
    }

    private YearMonth nextMonthToCreate(List<PartitionInfo> partitions) {
        return partitions.stream()
                .map(PartitionInfo::upperBound)
                .filter(Objects::nonNull)
                .max(YearMonth::compareTo)
                .orElse(null);
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static YearMonth parsePartitionUpperBound(String text) {
        // RANGE COLUMNS metadata contains a quoted SQL DATE literal, not a raw date.
        if (text == null || !text.matches("'[0-9]{4}-[0-9]{2}-[0-9]{2}'")) {
            throw new IllegalStateException("Invalid partition boundary: " + text);
        }
        LocalDate date = LocalDate.parse(text.substring(1, text.length() - 1));
        if (date.getDayOfMonth() != 1) {
            throw new IllegalStateException("Partition boundary must be the first day of a month: " + text);
        }
        return YearMonth.from(date);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of(properties.getZone()));
    }

    /** 运行日所在月 + 2 的分区名：p_YYYYMM。 */
    static String partitionNameFor(LocalDate today) {
        YearMonth month = YearMonth.from(today).plusMonths(MONTHS_AHEAD);
        return PARTITION_PREFIX + String.format(
                Locale.ROOT, "%04d%02d", month.getYear(), month.getMonthValue());
    }

    /** 分区上界（不含），与 V1 迁移脚本一致：下月 1 日，RANGE COLUMNS 字符串日期。 */
    static String upperBoundFor(LocalDate today) {
        return YearMonth.from(today).plusMonths(MONTHS_AHEAD + 1).atDay(1).toString();
    }

    private static String partitionNameFor(YearMonth month) {
        return PARTITION_PREFIX + String.format(
                Locale.ROOT, "%04d%02d", month.getYear(), month.getMonthValue());
    }

    /** 解析 p_YYYYMM 月度分区名；p_future、p_history 等非月度分区返回 null。 */
    static YearMonth partitionMonth(String partition) {
        if (partition == null || partition.length() != PARTITION_PREFIX.length() + 6
                || !partition.startsWith(PARTITION_PREFIX)) {
            return null;
        }
        try {
            return YearMonth.of(Integer.parseInt(partition.substring(2, 6)),
                    Integer.parseInt(partition.substring(6, 8)));
        } catch (RuntimeException failure) {
            return null;
        }
    }

    static String dropPartitionSql(String table, String partition) {
        return "ALTER TABLE `" + table + "` DROP PARTITION `" + partition + "`";
    }

    static String alterSql(String table, String partitionName, String upperBound) {
        return "ALTER TABLE `" + table + "` REORGANIZE PARTITION `" + FUTURE_PARTITION
                + "` INTO (PARTITION `" + partitionName + "` VALUES LESS THAN ('"
                + upperBound + "'), PARTITION `" + FUTURE_PARTITION
                + "` VALUES LESS THAN (MAXVALUE))";
    }

    private record PartitionInfo(String name, YearMonth upperBound) {
    }
}
