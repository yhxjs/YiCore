/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import com.yicore.engine.mapper.DataArchiveMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataArchiveBatchServiceTest {

    private static final Instant CUTOFF = Instant.parse("2026-07-01T00:00:00Z");
    private static final Instant ARCHIVED_AT = Instant.parse("2026-08-06T18:30:00Z");
    private static final int LIMIT = 500;

    @Mock
    private DataArchiveMapper mapper;

    private DataArchiveBatchService service;

    @BeforeEach
    void setUp() {
        service = new DataArchiveBatchService(mapper);
    }

    @Test
    void archivesThenDeletesExactlyTheLockedRows() {
        List<Long> ids = List.of(11L, 12L);
        when(mapper.lockExpiredExecutionSteps(CUTOFF, LIMIT)).thenReturn(ids);
        when(mapper.archiveExecutionSteps(ids, ARCHIVED_AT)).thenReturn(2);
        when(mapper.deleteExecutionSteps(ids, CUTOFF)).thenReturn(2);

        assertEquals(new DataArchiveBatchResult(2, 2), service.archiveOneBatch(
                DataRetentionDataset.EXEC_STEP, CUTOFF, ARCHIVED_AT, LIMIT));

        InOrder order = inOrder(mapper);
        order.verify(mapper).lockExpiredExecutionSteps(CUTOFF, LIMIT);
        order.verify(mapper).archiveExecutionSteps(ids, ARCHIVED_AT);
        order.verify(mapper).deleteExecutionSteps(ids, CUTOFF);
    }

    @Test
    void refusesCleanupWhenArchiveCountDoesNotMatch() {
        List<Long> ids = List.of(21L, 22L);
        when(mapper.lockExpiredExecutionJobs(CUTOFF, LIMIT)).thenReturn(ids);
        when(mapper.archiveExecutionJobs(ids, ARCHIVED_AT)).thenReturn(1);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.archiveOneBatch(
                        DataRetentionDataset.EXECUTION_JOB, CUTOFF, ARCHIVED_AT, LIMIT));

        assertEquals("archive row count mismatch for EXECUTION_JOB", thrown.getMessage());
        verify(mapper, never()).deleteExecutionJobs(anyList(), any());
    }

    @Test
    void throwsWhenCleanupCountDoesNotMatchSoTransactionRollsBack() {
        List<Long> ids = List.of(31L);
        when(mapper.lockExpiredCallbackDeliveries(CUTOFF, LIMIT)).thenReturn(ids);
        when(mapper.archiveCallbackDeliveries(ids, ARCHIVED_AT)).thenReturn(1);
        when(mapper.deleteCallbackDeliveries(ids, CUTOFF)).thenReturn(0);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.archiveOneBatch(
                        DataRetentionDataset.CALLBACK_DELIVERY, CUTOFF, ARCHIVED_AT, LIMIT));

        assertEquals("cleanup row count mismatch for CALLBACK_DELIVERY", thrown.getMessage());
    }

    @Test
    void auditArchiveCountMismatchPreventsCleanup() {
        List<Long> ids = List.of(51L, 52L);
        when(mapper.lockExpiredAuditLogs(CUTOFF, LIMIT)).thenReturn(ids);
        when(mapper.archiveAuditLogs(ids, ARCHIVED_AT)).thenReturn(1);

        assertEquals("archive row count mismatch for AUDIT_LOG", assertThrows(IllegalStateException.class,
                () -> service.archiveOneBatch(DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, LIMIT))
                .getMessage());
        verify(mapper, never()).deleteAuditLogs(anyList(), any());
    }

    @Test
    void auditCleanupCountMismatchFailsTheTransaction() {
        List<Long> ids = List.of(61L);
        when(mapper.lockExpiredAuditLogs(CUTOFF, LIMIT)).thenReturn(ids);
        when(mapper.archiveAuditLogs(ids, ARCHIVED_AT)).thenReturn(1);
        when(mapper.deleteAuditLogs(ids, CUTOFF)).thenReturn(0);

        assertEquals("cleanup row count mismatch for AUDIT_LOG", assertThrows(IllegalStateException.class,
                () -> service.archiveOneBatch(DataRetentionDataset.AUDIT_LOG, CUTOFF, ARCHIVED_AT, LIMIT))
                .getMessage());
    }

    @ParameterizedTest(name = "{0} routes to its mapper methods")
    @MethodSource("datasets")
    void routesEveryDatasetToItsMapperMethods(DataRetentionDataset dataset) {
        List<Long> ids = List.of(41L);
        stubSuccessfulBatch(dataset, ids);

        assertEquals(new DataArchiveBatchResult(1, 1), service.archiveOneBatch(
                dataset, CUTOFF, ARCHIVED_AT, LIMIT));

        verifySuccessfulBatchRoute(dataset, ids);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void returnsEmptyWithoutArchivingOrCleaningWhenNoRowsAreLocked() {
        when(mapper.lockExpiredExecutionLogs(CUTOFF, LIMIT)).thenReturn(List.of());

        DataArchiveBatchResult result = service.archiveOneBatch(
                DataRetentionDataset.EXEC_LOG, CUTOFF, ARCHIVED_AT, LIMIT);

        assertSame(DataArchiveBatchResult.EMPTY, result);
        verify(mapper).lockExpiredExecutionLogs(CUTOFF, LIMIT);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void rejectsNullDatasetCutoffAndArchivedAt() {
        assertThrows(NullPointerException.class,
                () -> service.archiveOneBatch(null, CUTOFF, ARCHIVED_AT, LIMIT));
        assertThrows(NullPointerException.class,
                () -> service.archiveOneBatch(DataRetentionDataset.EXEC_STEP, null, ARCHIVED_AT, LIMIT));
        assertThrows(NullPointerException.class,
                () -> service.archiveOneBatch(DataRetentionDataset.EXEC_STEP, CUTOFF, null, LIMIT));

        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveLimit(int limit) {
        assertThrows(IllegalArgumentException.class,
                () -> service.archiveOneBatch(DataRetentionDataset.EXEC_STEP, CUTOFF, ARCHIVED_AT, limit));

        verifyNoInteractions(mapper);
    }

    private static Stream<DataRetentionDataset> datasets() {
        return Stream.of(DataRetentionDataset.values());
    }

    private void stubSuccessfulBatch(DataRetentionDataset dataset, List<Long> ids) {
        switch (dataset) {
            case EXEC_STEP -> {
                when(mapper.lockExpiredExecutionSteps(CUTOFF, LIMIT)).thenReturn(ids);
                when(mapper.archiveExecutionSteps(ids, ARCHIVED_AT)).thenReturn(1);
                when(mapper.deleteExecutionSteps(ids, CUTOFF)).thenReturn(1);
            }
            case CALLBACK_DELIVERY -> {
                when(mapper.lockExpiredCallbackDeliveries(CUTOFF, LIMIT)).thenReturn(ids);
                when(mapper.archiveCallbackDeliveries(ids, ARCHIVED_AT)).thenReturn(1);
                when(mapper.deleteCallbackDeliveries(ids, CUTOFF)).thenReturn(1);
            }
            case EXECUTION_JOB -> {
                when(mapper.lockExpiredExecutionJobs(CUTOFF, LIMIT)).thenReturn(ids);
                when(mapper.archiveExecutionJobs(ids, ARCHIVED_AT)).thenReturn(1);
                when(mapper.deleteExecutionJobs(ids, CUTOFF)).thenReturn(1);
            }
            case EXEC_LOG -> {
                when(mapper.lockExpiredExecutionLogs(CUTOFF, LIMIT)).thenReturn(ids);
                when(mapper.archiveExecutionLogs(ids, ARCHIVED_AT)).thenReturn(1);
                when(mapper.deleteExecutionLogs(ids, CUTOFF)).thenReturn(1);
            }
            case AUDIT_LOG -> {
                when(mapper.lockExpiredAuditLogs(CUTOFF, LIMIT)).thenReturn(ids);
                when(mapper.archiveAuditLogs(ids, ARCHIVED_AT)).thenReturn(1);
                when(mapper.deleteAuditLogs(ids, CUTOFF)).thenReturn(1);
            }
        }
    }

    private void verifySuccessfulBatchRoute(DataRetentionDataset dataset, List<Long> ids) {
        switch (dataset) {
            case EXEC_STEP -> {
                verify(mapper).lockExpiredExecutionSteps(CUTOFF, LIMIT);
                verify(mapper).archiveExecutionSteps(ids, ARCHIVED_AT);
                verify(mapper).deleteExecutionSteps(ids, CUTOFF);
            }
            case CALLBACK_DELIVERY -> {
                verify(mapper).lockExpiredCallbackDeliveries(CUTOFF, LIMIT);
                verify(mapper).archiveCallbackDeliveries(ids, ARCHIVED_AT);
                verify(mapper).deleteCallbackDeliveries(ids, CUTOFF);
            }
            case EXECUTION_JOB -> {
                verify(mapper).lockExpiredExecutionJobs(CUTOFF, LIMIT);
                verify(mapper).archiveExecutionJobs(ids, ARCHIVED_AT);
                verify(mapper).deleteExecutionJobs(ids, CUTOFF);
            }
            case EXEC_LOG -> {
                verify(mapper).lockExpiredExecutionLogs(CUTOFF, LIMIT);
                verify(mapper).archiveExecutionLogs(ids, ARCHIVED_AT);
                verify(mapper).deleteExecutionLogs(ids, CUTOFF);
            }
            case AUDIT_LOG -> {
                verify(mapper).lockExpiredAuditLogs(CUTOFF, LIMIT);
                verify(mapper).archiveAuditLogs(ids, ARCHIVED_AT);
                verify(mapper).deleteAuditLogs(ids, CUTOFF);
            }
        }
    }
}
