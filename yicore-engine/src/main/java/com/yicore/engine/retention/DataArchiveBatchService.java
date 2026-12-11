/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import com.yicore.engine.mapper.DataArchiveMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Service
public class DataArchiveBatchService {

    private final DataArchiveMapper mapper;

    public DataArchiveBatchService(DataArchiveMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Transactional(rollbackFor = Exception.class)
    public DataArchiveBatchResult archiveOneBatch(
            DataRetentionDataset dataset,
            Instant cutoff,
            Instant archivedAt,
            int limit) {
        Objects.requireNonNull(dataset, "dataset");
        Objects.requireNonNull(cutoff, "cutoff");
        Objects.requireNonNull(archivedAt, "archivedAt");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }

        List<Long> ids = lock(dataset, cutoff, limit);
        if (ids.isEmpty()) {
            return DataArchiveBatchResult.EMPTY;
        }

        int archived = archive(dataset, ids, archivedAt);
        if (archived != ids.size()) {
            throw new IllegalStateException("archive row count mismatch for " + dataset);
        }

        int cleaned = cleanup(dataset, ids, cutoff);
        if (cleaned != ids.size()) {
            throw new IllegalStateException("cleanup row count mismatch for " + dataset);
        }
        return new DataArchiveBatchResult(archived, cleaned);
    }

    private List<Long> lock(DataRetentionDataset dataset, Instant cutoff, int limit) {
        return switch (dataset) {
            case EXEC_STEP -> mapper.lockExpiredExecutionSteps(cutoff, limit);
            case CALLBACK_DELIVERY -> mapper.lockExpiredCallbackDeliveries(cutoff, limit);
            case EXECUTION_JOB -> mapper.lockExpiredExecutionJobs(cutoff, limit);
            case EXEC_LOG -> mapper.lockExpiredExecutionLogs(cutoff, limit);
            case AUDIT_LOG -> mapper.lockExpiredAuditLogs(cutoff, limit);
        };
    }

    private int archive(DataRetentionDataset dataset, List<Long> ids, Instant archivedAt) {
        return switch (dataset) {
            case EXEC_STEP -> mapper.archiveExecutionSteps(ids, archivedAt);
            case CALLBACK_DELIVERY -> mapper.archiveCallbackDeliveries(ids, archivedAt);
            case EXECUTION_JOB -> mapper.archiveExecutionJobs(ids, archivedAt);
            case EXEC_LOG -> mapper.archiveExecutionLogs(ids, archivedAt);
            case AUDIT_LOG -> mapper.archiveAuditLogs(ids, archivedAt);
        };
    }

    private int cleanup(DataRetentionDataset dataset, List<Long> ids, Instant cutoff) {
        return switch (dataset) {
            case EXEC_STEP -> mapper.deleteExecutionSteps(ids, cutoff);
            case CALLBACK_DELIVERY -> mapper.deleteCallbackDeliveries(ids, cutoff);
            case EXECUTION_JOB -> mapper.deleteExecutionJobs(ids, cutoff);
            case EXEC_LOG -> mapper.deleteExecutionLogs(ids, cutoff);
            case AUDIT_LOG -> mapper.deleteAuditLogs(ids, cutoff);
        };
    }
}
