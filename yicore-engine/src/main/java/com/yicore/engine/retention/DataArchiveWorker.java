/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import com.yicore.engine.mapper.DataArchiveMapper;
import com.yicore.engine.observability.OperationalMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

@Component
public class DataArchiveWorker {

    private static final Logger log = LoggerFactory.getLogger(DataArchiveWorker.class);

    private final DataArchiveBatchService batches;
    private final DataArchiveMapper mapper;
    private final DataRetentionProperties properties;
    private final Clock clock;
    private final EnumMap<DataRetentionDataset, AtomicReference<Instant>> hotOldest;
    private final EnumMap<DataRetentionDataset, AtomicReference<Instant>> archiveOldest;

    private OperationalMetrics operationalMetrics;

    @Autowired
    public DataArchiveWorker(
            DataArchiveBatchService batches,
            DataArchiveMapper mapper,
            DataRetentionProperties properties) {
        this(batches, mapper, properties, Clock.systemUTC());
    }

    DataArchiveWorker(
            DataArchiveBatchService batches,
            DataArchiveMapper mapper,
            DataRetentionProperties properties,
            Clock clock) {
        this.batches = Objects.requireNonNull(batches, "batches");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.hotOldest = references();
        this.archiveOldest = references();
    }

    @Scheduled(
            cron = "${yicore.data-retention.cron:0 */10 * * * *}",
            zone = "${yicore.data-retention.zone:Asia/Shanghai}",
            scheduler = "ycArchiveTaskScheduler")
    public int archiveExpiredData() {
        if (!properties.isEnabled()) {
            return 0;
        }
        Instant runAt = clock.instant();
        int cleaned = 0;
        try {
            for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
                cleaned += archiveDataset(dataset, runAt);
            }
            return cleaned;
        } finally {
            refreshOldestRecordTimes();
        }
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics metrics) {
        operationalMetrics = Objects.requireNonNull(metrics, "metrics");
        for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
            metrics.bindDataRetentionBatchLimit(dataset.metricTag());
            metrics.bindDataRetentionHotPolicy(dataset.metricTag(), () -> properties.isEnabled()
                    ? properties.hotDays(dataset) * 86_400L : Double.NaN);
            metrics.bindDataRetentionOldest(dataset.metricTag(), "hot", hotOldest.get(dataset)::get);
            metrics.bindDataRetentionOldest(
                    dataset.metricTag(), "archive", archiveOldest.get(dataset)::get);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void refreshOldestRecordTimesOnApplicationReady() {
        refreshOldestRecordTimes();
    }

    public void refreshOldestRecordTimes() {
        for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
            refresh(dataset, "hot", hotOldest.get(dataset), () -> oldestHot(dataset));
            refresh(dataset, "archive", archiveOldest.get(dataset), () -> oldestArchive(dataset));
        }
    }

    private int archiveDataset(DataRetentionDataset dataset, Instant runAt) {
        Instant cutoff = runAt.minus(properties.hotDays(dataset), ChronoUnit.DAYS);
        int total = 0;
        for (int index = 0; index < properties.getMaxBatchesPerDataset(); index++) {
            DataArchiveBatchResult result;
            try {
                result = batches.archiveOneBatch(
                        dataset, cutoff, runAt, properties.getBatchSize());
            } catch (RuntimeException failure) {
                if (operationalMetrics != null) {
                    operationalMetrics.recordDataRetentionFailure(dataset.metricTag());
                }
                log.warn("data retention batch failed dataset={}: {}",
                        dataset.metricTag(), failure.getMessage(), failure);
                break;
            }
            if (operationalMetrics != null) {
                operationalMetrics.recordDataRetentionRows(
                        dataset.metricTag(), "archive", result.archivedRows());
                operationalMetrics.recordDataRetentionRows(
                        dataset.metricTag(), "cleanup", result.cleanedRows());
            }
            total += result.cleanedRows();
            if (result.cleanedRows() < properties.getBatchSize()) {
                break;
            }
            if (index + 1 == properties.getMaxBatchesPerDataset()) {
                if (operationalMetrics != null) {
                    operationalMetrics.recordDataRetentionBatchLimit(dataset.metricTag());
                }
                log.warn("data retention batch budget exhausted dataset={} rows={} batchSize={} maxBatches={}; "
                                + "check oldest hot record age and incoming row rate",
                        dataset.metricTag(), total, properties.getBatchSize(), properties.getMaxBatchesPerDataset());
            }
        }
        return total;
    }

    private Instant oldestHot(DataRetentionDataset dataset) {
        return switch (dataset) {
            case EXEC_STEP -> mapper.selectOldestHotExecutionStep();
            case CALLBACK_DELIVERY -> mapper.selectOldestHotCallbackDelivery();
            case EXECUTION_JOB -> mapper.selectOldestHotExecutionJob();
            case EXEC_LOG -> mapper.selectOldestHotExecutionLog();
            case AUDIT_LOG -> mapper.selectOldestHotAuditLog();
        };
    }

    private Instant oldestArchive(DataRetentionDataset dataset) {
        return switch (dataset) {
            case EXEC_STEP -> mapper.selectOldestArchiveExecutionStep();
            case CALLBACK_DELIVERY -> mapper.selectOldestArchiveCallbackDelivery();
            case EXECUTION_JOB -> mapper.selectOldestArchiveExecutionJob();
            case EXEC_LOG -> mapper.selectOldestArchiveExecutionLog();
            case AUDIT_LOG -> mapper.selectOldestArchiveAuditLog();
        };
    }

    private static EnumMap<DataRetentionDataset, AtomicReference<Instant>> references() {
        EnumMap<DataRetentionDataset, AtomicReference<Instant>> references =
                new EnumMap<>(DataRetentionDataset.class);
        for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
            references.put(dataset, new AtomicReference<>());
        }
        return references;
    }

    private void refresh(
            DataRetentionDataset dataset,
            String tier,
            AtomicReference<Instant> target,
            Supplier<Instant> query) {
        try {
            target.set(query.get());
        } catch (RuntimeException failure) {
            if (operationalMetrics != null) {
                operationalMetrics.recordDataRetentionOldestRefreshFailure(dataset.metricTag(), tier);
            }
            log.warn("data retention oldest timestamp refresh failed dataset={} tier={}: {}",
                    dataset.metricTag(), tier, failure.getMessage(), failure);
        }
    }
}
