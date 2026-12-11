/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.runtime.registry.ChainArtifactKey;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.runtime.ir.IrDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Marks expired unfinished records UNKNOWN without inferring a business outcome. */
@Component
public final class UnknownTraceReconciler {
    private static final Logger log = LoggerFactory.getLogger(UnknownTraceReconciler.class);
    private static final int DEFAULT_BATCH_SIZE = 100;
    private static final int MAX_BATCH_SIZE = 200;

    private final YcExecLogMapper logs;
    private final PublishedArtifactLoader artifacts;
    private final Clock clock;
    private final Duration grace;
    private final int batchSize;
    private long cursor;

    @Autowired
    public UnknownTraceReconciler(
            YcExecLogMapper logs,
            PublishedArtifactLoader artifacts,
            @Value("${yicore.execution.unknown-grace-ms:300000}") long graceMillis,
            @Value("${yicore.execution.unknown-reconcile-batch-size:100}") int batchSize
    ) {
        this(logs, artifacts, Clock.systemUTC(), Duration.ofMillis(graceMillis), batchSize);
    }

    public UnknownTraceReconciler(
            YcExecLogMapper logs,
            PublishedArtifactLoader artifacts,
            Clock clock,
            Duration grace
    ) {
        this(logs, artifacts, clock, grace, DEFAULT_BATCH_SIZE);
    }

    UnknownTraceReconciler(
            YcExecLogMapper logs,
            PublishedArtifactLoader artifacts,
            Clock clock,
            Duration grace,
            int batchSize
    ) {
        this.logs = Objects.requireNonNull(logs, "logs");
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (grace == null || grace.isNegative()) {
            throw new IllegalArgumentException("grace must not be negative");
        }
        this.grace = grace;
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        this.batchSize = Math.min(batchSize, MAX_BATCH_SIZE);
    }

    public boolean reconcile(YcExecLog record) {
        return reconcile(record, new HashMap<>());
    }

    public int reconcileBatch(List<YcExecLog> records) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        Map<ChainVersion, TimeoutResolution> resolutions = new HashMap<>();
        Set<ChainArtifactKey> keysToPreload = new LinkedHashSet<>();
        for (YcExecLog record : records) {
            if (unfinished(record) && !missingRequiredFields(record)) {
                try {
                    keysToPreload.add(new ChainArtifactKey(record.getChainName(), record.getChainVersion()));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        if (!keysToPreload.isEmpty()) {
            try {
                var loaded = artifacts.loadChains(keysToPreload);
                if (loaded != null) {
                    for (var entry : loaded.entrySet()) {
                        var artifact = entry.getValue();
                        ChainVersion cv = new ChainVersion(entry.getKey().chainCode(), entry.getKey().version());
                        if (artifact != null && artifact.document() != null && artifact.document().limits() != null
                                && artifact.document().limits().timeoutMs() > 0) {
                            resolutions.put(cv, TimeoutResolution.available(artifact.document().limits().timeoutMs()));
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        List<YcExecLog> expiredRecords = new java.util.ArrayList<>();
        for (YcExecLog record : records) {
            if (!unfinished(record)) {
                continue;
            }
            if (missingRequiredFields(record)) {
                warnSkip(record, "required execution fields are missing", null);
                continue;
            }
            TimeoutResolution resolution = resolveTimeout(record, resolutions);
            if (!resolution.available()) {
                continue;
            }
            Instant expiresAt = record.getStartTime().toInstant()
                    .plusMillis(resolution.timeoutMs())
                    .plus(grace);
            if (clock.instant().isBefore(expiresAt)) {
                continue;
            }
            expiredRecords.add(record);
        }
        if (expiredRecords.isEmpty()) {
            return 0;
        }
        if (expiredRecords.size() == 1) {
            YcExecLog single = expiredRecords.getFirst();
            try {
                if (logs.markUnknownIfUnfinished(single.getId()) == 1) {
                    single.setTraceStatus(TraceStatus.UNKNOWN.name());
                    return 1;
                }
                refreshAfterConflict(List.of(single));
            } catch (RuntimeException failure) {
                warnSkip(single, "UNKNOWN persistence failed", failure);
            }
            return 0;
        }

        List<Long> ids = expiredRecords.stream().map(YcExecLog::getId).toList();
        int reconciled = 0;
        try {
            reconciled = logs.markUnknownBatchIfUnfinished(ids);
            if (reconciled == expiredRecords.size()) {
                for (YcExecLog r : expiredRecords) {
                    r.setTraceStatus(TraceStatus.UNKNOWN.name());
                }
            } else {
                refreshAfterConflict(expiredRecords);
            }
        } catch (RuntimeException failure) {
            log.warn("Batch UNKNOWN persistence failed for {} records: {}",
                    ids.size(), failure.getMessage(), failure);
            for (YcExecLog r : expiredRecords) {
                try {
                    if (logs.markUnknownIfUnfinished(r.getId()) == 1) {
                        r.setTraceStatus(TraceStatus.UNKNOWN.name());
                        reconciled++;
                    } else {
                        refreshAfterConflict(List.of(r));
                    }
                } catch (RuntimeException singleFailure) {
                    warnSkip(r, "UNKNOWN persistence failed", singleFailure);
                }
            }
        }
        return reconciled;
    }

    private boolean reconcile(
            YcExecLog record,
            Map<ChainVersion, TimeoutResolution> resolutions
    ) {
        if (!unfinished(record)) {
            return false;
        }
        if (missingRequiredFields(record)) {
            warnSkip(record, "required execution fields are missing", null);
            return false;
        }
        TimeoutResolution resolution = resolveTimeout(record, resolutions);
        if (!resolution.available()) {
            return false;
        }
        Instant expiresAt = record.getStartTime().toInstant()
                .plusMillis(resolution.timeoutMs())
                .plus(grace);
        if (clock.instant().isBefore(expiresAt)) {
            return false;
        }
        try {
            if (logs.markUnknownIfUnfinished(record.getId()) != 1) {
                refreshAfterConflict(List.of(record));
                return false;
            }
        } catch (RuntimeException failure) {
            warnSkip(record, "UNKNOWN persistence failed", failure);
            return false;
        }
        record.setTraceStatus(TraceStatus.UNKNOWN.name());
        return true;
    }

    /** A failed CAS means another writer may have finalized the execution; never infer its outcome. */
    private void refreshAfterConflict(List<YcExecLog> records) {
        try {
            Map<Long, YcExecLog> persisted = new HashMap<>();
            for (YcExecLog current : logs.selectByIds(records.stream().map(YcExecLog::getId).toList())) {
                persisted.put(current.getId(), current);
            }
            for (YcExecLog record : records) {
                YcExecLog current = persisted.get(record.getId());
                if (current == null) continue;
                record.setTraceStatus(current.getTraceStatus());
                record.setSuccess(current.getSuccess());
                record.setResponseJson(current.getResponseJson());
                record.setErrorMsg(current.getErrorMsg());
                record.setErrorStack(current.getErrorStack());
                record.setEndTime(current.getEndTime());
                record.setDurationMs(current.getDurationMs());
                record.setLastEventSequence(current.getLastEventSequence());
                record.setCallbackStatus(current.getCallbackStatus());
                record.setCallbackAttempts(current.getCallbackAttempts());
            }
        } catch (RuntimeException failure) {
            // Keep the original read snapshot if refresh fails; do not retry an already-applied update.
            log.warn("UNKNOWN reconciliation refresh failed for {} records ({})",
                    records.size(), failure.getClass().getName());
        }
    }

    @Scheduled(fixedDelayString = "${yicore.execution.unknown-reconcile-delay-ms:60000}")
    public int reconcileScheduled() {
        List<YcExecLog> candidates = logs.selectUnfinishedCandidates(cursor, batchSize);
        if (candidates == null || candidates.isEmpty()) {
            cursor = 0;
            return 0;
        }
        int reconciled = reconcileBatch(candidates);
        YcExecLog tail = candidates.getLast();
        if (candidates.size() < batchSize || tail.getId() == null) {
            cursor = 0;
        } else {
            cursor = tail.getId();
        }
        return reconciled;
    }

    private TimeoutResolution resolveTimeout(
            YcExecLog record,
            Map<ChainVersion, TimeoutResolution> resolutions
    ) {
        ChainVersion key = new ChainVersion(record.getChainName(), record.getChainVersion());
        TimeoutResolution cached = resolutions.get(key);
        if (cached != null) {
            return cached;
        }
        TimeoutResolution resolved;
        try {
            IrDocument document = artifacts.loadExactDocument(key.chainCode(), key.version());
            if (document == null || document.limits() == null
                    || document.limits().timeoutMs() <= 0) {
                warnSkip(record, "exact chain version is unavailable", null);
                resolved = TimeoutResolution.unavailable();
            } else {
                resolved = TimeoutResolution.available(document.limits().timeoutMs());
            }
        } catch (RuntimeException failure) {
            warnSkip(record, failure.getMessage(), failure);
            resolved = TimeoutResolution.unavailable();
        }
        resolutions.put(key, resolved);
        return resolved;
    }

    private static boolean unfinished(YcExecLog record) {
        return record != null && record.getSuccess() == null
                && (TraceStatus.PENDING.name().equals(record.getTraceStatus())
                || "RUNNING".equals(record.getTraceStatus()));
    }

    private static boolean missingRequiredFields(YcExecLog record) {
        return record.getId() == null || record.getStartTime() == null
                || blank(record.getChainName()) || blank(record.getChainVersion());
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static void warnSkip(YcExecLog record, String reason, Throwable failure) {
        log.warn("UNKNOWN reconciliation skipped execId={} chain={}@{}: {}",
                record.getId(), record.getChainName(), record.getChainVersion(), reason, failure);
    }

    private record ChainVersion(String chainCode, String version) {
    }

    private record TimeoutResolution(long timeoutMs, boolean available) {
        private static TimeoutResolution available(long timeoutMs) {
            return new TimeoutResolution(timeoutMs, true);
        }

        private static TimeoutResolution unavailable() {
            return new TimeoutResolution(0, false);
        }
    }
}
