/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import com.yicore.engine.mapper.DataArchiveMapper;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataArchiveWorkerTest {

    private static final Instant NOW = Instant.parse("2026-08-06T18:30:00Z");

    @Mock
    private DataArchiveBatchService batches;
    @Mock
    private DataArchiveMapper mapper;

    private DataRetentionProperties properties;

    @BeforeEach
    void setUp() {
        properties = new DataRetentionProperties();
        properties.setBatchSize(10);
        properties.setMaxBatchesPerDataset(2);
    }

    @Test
    void runsDatasetsInDependencyOrderWithApprovedCutoffs() {
        when(batches.archiveOneBatch(any(), any(), eq(NOW), eq(10)))
                .thenReturn(new DataArchiveBatchResult(3, 3));

        assertEquals(15, worker().archiveExpiredData());

        InOrder order = inOrder(batches);
        order.verify(batches).archiveOneBatch(DataRetentionDataset.EXEC_STEP,
                NOW.minusSeconds(14L * 24 * 60 * 60), NOW, 10);
        order.verify(batches).archiveOneBatch(DataRetentionDataset.CALLBACK_DELIVERY,
                NOW.minusSeconds(90L * 24 * 60 * 60), NOW, 10);
        order.verify(batches).archiveOneBatch(DataRetentionDataset.EXECUTION_JOB,
                NOW.minusSeconds(30L * 24 * 60 * 60), NOW, 10);
        order.verify(batches).archiveOneBatch(DataRetentionDataset.EXEC_LOG,
                NOW.minusSeconds(90L * 24 * 60 * 60), NOW, 10);
        order.verify(batches).archiveOneBatch(DataRetentionDataset.AUDIT_LOG,
                NOW.minusSeconds(90L * 24 * 60 * 60), NOW, 10);
    }

    @Test
    void disabledWorkerDoesNotCallTheBatchServiceOrMapper() {
        properties.setEnabled(false);

        assertEquals(0, worker().archiveExpiredData());

        verifyNoInteractions(batches, mapper);
    }

    @Test
    void bindsZeroBatchLimitCountersBeforeTheFirstArchiveRun() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        worker().setOperationalMetrics(new OperationalMetrics(registry));

        for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
            assertEquals(0, registry.get("yicore.data.retention.batch.limit")
                    .tag("dataset", dataset.metricTag()).counter().count());
            assertEquals(properties.hotDays(dataset) * 86_400L,
                    registry.get("yicore.data.retention.hot.policy")
                            .tags("dataset", dataset.metricTag(), "tier", "hot").gauge().value());
        }
        verifyNoInteractions(batches, mapper);
    }

    @Test
    void exportsConfiguredHotRetentionPolicyInSeconds() {
        properties.setTroubleshootingHotDays(7);
        properties.setBusinessHotDays(30);
        properties.setAuditHotDays(31);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        worker().setOperationalMetrics(new OperationalMetrics(registry));

        for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
            assertEquals(properties.hotDays(dataset) * 86_400L,
                    registry.get("yicore.data.retention.hot.policy")
                            .tags("dataset", dataset.metricTag(), "tier", "hot").gauge().value());
        }
        properties.setTroubleshootingHotDays(30);
        assertEquals(30L * 86_400, registry.get("yicore.data.retention.hot.policy")
                .tags("dataset", "exec_step", "tier", "hot").gauge().value());
        verifyNoInteractions(batches, mapper);
    }

    @Test
    void disabledRetentionExportsNaNPolicyForEveryDataset() {
        properties.setEnabled(false);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        worker().setOperationalMetrics(new OperationalMetrics(registry));

        for (DataRetentionDataset dataset : DataRetentionDataset.values()) {
            assertTrue(Double.isNaN(registry.get("yicore.data.retention.hot.policy")
                    .tags("dataset", dataset.metricTag(), "tier", "hot").gauge().value()));
        }
        verifyNoInteractions(batches, mapper);
    }

    @Test
    void isolatesOneDatasetFailureAndRecordsRowsForLaterDatasets() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DataArchiveWorker worker = worker();
        worker.setOperationalMetrics(new OperationalMetrics(registry));
        when(batches.archiveOneBatch(eq(DataRetentionDataset.EXEC_STEP), any(), eq(NOW), eq(10)))
                .thenThrow(new IllegalStateException("database unavailable"));
        when(batches.archiveOneBatch(eq(DataRetentionDataset.CALLBACK_DELIVERY), any(), eq(NOW), eq(10)))
                .thenReturn(new DataArchiveBatchResult(2, 2));
        when(batches.archiveOneBatch(eq(DataRetentionDataset.EXECUTION_JOB), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);
        when(batches.archiveOneBatch(eq(DataRetentionDataset.EXEC_LOG), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);
        when(batches.archiveOneBatch(eq(DataRetentionDataset.AUDIT_LOG), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);

        assertEquals(2, worker.archiveExpiredData());

        verify(batches).archiveOneBatch(
                eq(DataRetentionDataset.EXEC_STEP), any(), eq(NOW), eq(10));
        assertEquals(1, registry.get("yicore.data.retention.failures")
                .tag("dataset", "exec_step").counter().count());
        assertEquals(2, registry.get("yicore.data.retention.rows")
                .tags("dataset", "callback_delivery", "operation", "archive")
                .counter().count());
        assertEquals(2, registry.get("yicore.data.retention.rows")
                .tags("dataset", "callback_delivery", "operation", "cleanup")
                .counter().count());
        verify(batches).archiveOneBatch(eq(DataRetentionDataset.EXECUTION_JOB), any(), eq(NOW), eq(10));
        verify(batches).archiveOneBatch(eq(DataRetentionDataset.EXEC_LOG), any(), eq(NOW), eq(10));
        verify(batches).archiveOneBatch(eq(DataRetentionDataset.AUDIT_LOG), any(), eq(NOW), eq(10));
    }

    @Test
    void refreshesOldestTimesIndependentlyForEveryTier() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DataArchiveWorker worker = worker();
        worker.setOperationalMetrics(new OperationalMetrics(registry));
        Instant stepHot = Instant.parse("2026-01-01T00:00:00Z");
        Instant stepArchive = Instant.parse("2025-01-01T00:00:00Z");
        Instant callbackHot = Instant.parse("2026-02-01T00:00:00Z");
        Instant callbackArchive = Instant.parse("2025-02-01T00:00:00Z");
        Instant jobHot = Instant.parse("2026-03-01T00:00:00Z");
        Instant jobArchive = Instant.parse("2025-03-01T00:00:00Z");
        Instant logHot = Instant.parse("2026-04-01T00:00:00Z");
        Instant logArchive = Instant.parse("2025-04-01T00:00:00Z");
        Instant auditHot = Instant.parse("2026-05-01T00:00:00Z");
        Instant auditArchive = Instant.parse("2025-05-01T00:00:00Z");
        when(mapper.selectOldestHotExecutionStep()).thenReturn(stepHot);
        when(mapper.selectOldestArchiveExecutionStep()).thenReturn(stepArchive);
        when(mapper.selectOldestHotCallbackDelivery()).thenReturn(callbackHot);
        when(mapper.selectOldestArchiveCallbackDelivery()).thenReturn(callbackArchive);
        when(mapper.selectOldestHotExecutionJob()).thenReturn(jobHot);
        when(mapper.selectOldestArchiveExecutionJob()).thenReturn(jobArchive);
        when(mapper.selectOldestHotExecutionLog()).thenReturn(logHot);
        when(mapper.selectOldestArchiveExecutionLog()).thenReturn(logArchive);
        when(mapper.selectOldestHotAuditLog()).thenReturn(auditHot);
        when(mapper.selectOldestArchiveAuditLog()).thenReturn(auditArchive);

        worker.refreshOldestRecordTimes();

        assertEquals(stepHot.getEpochSecond(), gauge(registry, "exec_step", "hot"));
        assertEquals(stepArchive.getEpochSecond(), gauge(registry, "exec_step", "archive"));
        assertEquals(callbackHot.getEpochSecond(), gauge(registry, "callback_delivery", "hot"));
        assertEquals(callbackArchive.getEpochSecond(), gauge(registry, "callback_delivery", "archive"));
        assertEquals(jobHot.getEpochSecond(), gauge(registry, "execution_job", "hot"));
        assertEquals(jobArchive.getEpochSecond(), gauge(registry, "execution_job", "archive"));
        assertEquals(logHot.getEpochSecond(), gauge(registry, "exec_log", "hot"));
        assertEquals(logArchive.getEpochSecond(), gauge(registry, "exec_log", "archive"));
        assertEquals(auditHot.getEpochSecond(), gauge(registry, "audit_log", "hot"));
        assertEquals(auditArchive.getEpochSecond(), gauge(registry, "audit_log", "archive"));

        when(mapper.selectOldestArchiveExecutionJob()).thenThrow(new IllegalStateException("offline"));
        worker.refreshOldestRecordTimes();

        assertEquals(jobArchive.getEpochSecond(), gauge(registry, "execution_job", "archive"));
        assertEquals(1, registry.get("yicore.data.retention.oldest.refresh.failures")
                .tags("dataset", "execution_job", "tier", "archive").counter().count());
        assertEquals(logHot.getEpochSecond(), gauge(registry, "exec_log", "hot"));
    }

    @Test
    void recordsFullBatchBudgetAndResumesTheBacklogOnTheNextRun() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DataArchiveWorker worker = worker();
        worker.setOperationalMetrics(new OperationalMetrics(registry));
        when(batches.archiveOneBatch(eq(DataRetentionDataset.EXEC_STEP), any(), eq(NOW), eq(10)))
                .thenReturn(new DataArchiveBatchResult(10, 10), new DataArchiveBatchResult(10, 10),
                        new DataArchiveBatchResult(3, 3));
        when(batches.archiveOneBatch(eq(DataRetentionDataset.CALLBACK_DELIVERY), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);
        when(batches.archiveOneBatch(eq(DataRetentionDataset.EXECUTION_JOB), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);
        when(batches.archiveOneBatch(eq(DataRetentionDataset.EXEC_LOG), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);
        when(batches.archiveOneBatch(eq(DataRetentionDataset.AUDIT_LOG), any(), eq(NOW), eq(10)))
                .thenReturn(DataArchiveBatchResult.EMPTY);

        assertEquals(20, worker.archiveExpiredData());
        verify(batches, times(2)).archiveOneBatch(eq(DataRetentionDataset.EXEC_STEP), any(), eq(NOW), eq(10));
        assertEquals(1, registry.get("yicore.data.retention.batch.limit")
                .tag("dataset", "exec_step").counter().count());

        assertEquals(3, worker.archiveExpiredData());
        assertEquals(1, registry.get("yicore.data.retention.batch.limit")
                .tag("dataset", "exec_step").counter().count());
        assertEquals(0, registry.get("yicore.data.retention.batch.limit")
                .tag("dataset", "callback_delivery").counter().count());
    }

    private DataArchiveWorker worker() {
        return new DataArchiveWorker(batches, mapper, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static double gauge(SimpleMeterRegistry registry, String dataset, String tier) {
        return registry.get("yicore.data.retention.oldest.timestamp")
                .tags("dataset", dataset, "tier", tier).gauge().value();
    }
}
