/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.ir.IrDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.apache.ibatis.annotations.Select;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.lang.reflect.InvocationTargetException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UnknownTraceReconcilerTest {
    @Test
    void unfinishedCandidateMapperUsesBoundedKeysetSql() {
        var method = java.util.Arrays.stream(YcExecLogMapper.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals("selectUnfinishedCandidates"))
                .findFirst()
                .orElseThrow();
        String sql = String.join(" ", method.getAnnotation(Select.class).value())
                .toLowerCase()
                .replaceAll("\\s+", " ");

        assertAll(
                () -> assertEquals(2, method.getParameterCount()),
                () -> assertTrue(sql.contains("id > #{cursor}")),
                () -> assertTrue(sql.contains("order by id")),
                () -> assertTrue(sql.contains("limit #{batchsize}")));
    }

    @Test
    void scheduledScanAdvancesAndWrapsCursorAndCachesEachVersionPerPage() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        List<YcExecLog> firstPage = List.of(
                unfinished(10L, "orders", "5", now),
                unfinished(11L, "orders", "5", now));
        List<YcExecLog> tailPage = List.of(
                unfinished(20L, "orders", "5", now));
        AtomicInteger scans = new AtomicInteger();
        YcExecLogMapper mapper = mock(YcExecLogMapper.class, invocation -> {
            if (invocation.getMethod().getName().equals("selectUnfinishedCandidates")) {
                return switch (scans.getAndIncrement()) {
                    case 0 -> firstPage;
                    case 1 -> tailPage;
                    default -> List.of();
                };
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        UnknownTraceReconciler reconciler = batchReconciler(
                mapper, artifacts, now, 2);

        assertEquals(0, reconciler.reconcileScheduled());
        assertEquals(0, reconciler.reconcileScheduled());
        assertEquals(0, reconciler.reconcileScheduled());

        assertAll(
                () -> assertEquals(List.of(
                                List.of(0L, 2),
                                List.of(11L, 2),
                                List.of(0L, 2)),
                        keysetCalls(mapper)),
                () -> verify(artifacts, times(2)).loadExactDocument("orders", "5"));
    }

    @Test
    void scheduledPageCachesMissingVersionAndWarnsOnlyOnce() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLogMapper mapper = mock(YcExecLogMapper.class, invocation -> {
            if (invocation.getMethod().getName().equals("selectUnfinishedCandidates")) {
                return List.of(
                        unfinished(30L, "missing", "1", now.minusSeconds(600)),
                        unfinished(31L, "missing", "1", now.minusSeconds(600)));
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("missing", "1")).thenReturn(null);
        UnknownTraceReconciler reconciler = batchReconciler(
                mapper, artifacts, now, 10);
        Logger logger = (Logger) LoggerFactory.getLogger(UnknownTraceReconciler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertEquals(0, reconciler.reconcileScheduled());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertAll(
                () -> verify(artifacts).loadExactDocument("missing", "1"),
                () -> assertEquals(1, appender.list.stream()
                        .filter(event -> event.getLevel() == Level.WARN)
                        .count()));
    }

    @Test
    void configuredBatchSizeIsCappedAtTwoHundred() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLogMapper mapper = mock(YcExecLogMapper.class, invocation -> {
            if (invocation.getMethod().getName().equals("selectUnfinishedCandidates")) {
                return List.of();
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        UnknownTraceReconciler reconciler = batchReconciler(
                mapper, mock(PublishedArtifactLoader.class), now, 500);

        assertEquals(0, reconciler.reconcileScheduled());
        assertEquals(List.of(List.of(0L, 200)), keysetCalls(mapper));
    }

    @Test
    void configuredBatchSizeMustBePositive() throws Exception {
        InvocationTargetException failure = assertThrows(InvocationTargetException.class, () ->
                batchConstructor().newInstance(
                        mock(YcExecLogMapper.class), mock(PublishedArtifactLoader.class),
                        Clock.systemUTC(), Duration.ZERO, 0));

        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
    }

    @Test
    void scheduledReconciliationUsesEachExactVersionDeadlineAndCasById() throws Exception {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog expired = unfinished(1L, "orders", "5", now.minusSeconds(66));
        YcExecLog active = unfinished(2L, "orders", "5", now.minusSeconds(64));
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.selectUnfinishedCandidates(0L, 100)).thenReturn(List.of(expired, active));
        when(mapper.markUnknownIfUnfinished(1L)).thenReturn(1);
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                mapper, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));

        assertTrue(UnknownTraceReconciler.class.isAnnotationPresent(Component.class));
        assertNotNull(UnknownTraceReconciler.class.getMethod("reconcileScheduled")
                .getAnnotation(Scheduled.class));
        assertEquals(1, reconciler.reconcileScheduled());

        verify(mapper).markUnknownIfUnfinished(1L);
        assertEquals("UNKNOWN", expired.getTraceStatus());
        assertEquals("RUNNING", active.getTraceStatus());
    }

    @Test
    void missingOrInvalidExactVersionIsSkippedWithoutGuessingOutcome() throws Exception {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog missing = unfinished(3L, "missing", "1", now.minusSeconds(600));
        YcExecLog invalid = unfinished(4L, "invalid", "2", now.minusSeconds(600));
        YcExecLog malformed = unfinished(5L, "orders", null, now.minusSeconds(600));
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.selectUnfinishedCandidates(0L, 100))
                .thenReturn(List.of(missing, invalid, malformed));
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("missing", "1")).thenReturn(null);
        when(artifacts.loadExactDocument("invalid", "2"))
                .thenThrow(new IllegalStateException("bad IR"));
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                mapper, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));

        assertEquals(0, assertDoesNotThrow(reconciler::reconcileScheduled));
        verify(mapper, never()).markUnknownIfUnfinished(anyLong());
    }

    @Test
    void unfinishedRecordsWithMissingRequiredFieldsWarnWhileNormalSkipsStaySilent() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog missingId = unfinished(6L, "orders", "5", now.minusSeconds(600));
        missingId.setId(null);
        YcExecLog missingStart = unfinished(7L, "orders", "5", now.minusSeconds(600));
        missingStart.setStartTime(null);
        YcExecLog missingChain = unfinished(8L, "orders", "5", now.minusSeconds(600));
        missingChain.setChainName(null);
        YcExecLog missingVersion = unfinished(9L, "orders", "5", now.minusSeconds(600));
        missingVersion.setChainVersion(null);
        YcExecLog completed = unfinished(10L, "orders", "5", now.minusSeconds(600));
        completed.setSuccess(1);
        completed.setTraceStatus(TraceStatus.COMPLETE.name());
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                mapper, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
        Logger logger = (Logger) LoggerFactory.getLogger(UnknownTraceReconciler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertFalse(reconciler.reconcile(null));
            assertFalse(reconciler.reconcile(completed));
            assertFalse(reconciler.reconcile(missingId));
            assertFalse(reconciler.reconcile(missingStart));
            assertFalse(reconciler.reconcile(missingChain));
            assertFalse(reconciler.reconcile(missingVersion));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertEquals(4, appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .count());
        verifyNoInteractions(mapper, artifacts);
    }

    @Test
    void casPersistenceFailureWarnsAndLeavesRecordUnchanged() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog record = unfinished(40L, "orders", "5", now.minusSeconds(66));
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.markUnknownIfUnfinished(40L))
                .thenThrow(new IllegalStateException("database unavailable"));
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                mapper, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
        Logger logger = (Logger) LoggerFactory.getLogger(UnknownTraceReconciler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertFalse(assertDoesNotThrow(() -> reconciler.reconcile(record)));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertEquals("RUNNING", record.getTraceStatus());
        assertEquals(1, appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .count());
    }

    @Test
    void reconcileBatchWithMultipleExpiredRecordsUsesBatchUpdate() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog expired1 = unfinished(101L, "orders", "5", now.minusSeconds(70));
        YcExecLog expired2 = unfinished(102L, "orders", "5", now.minusSeconds(80));
        YcExecLog active = unfinished(103L, "orders", "5", now.minusSeconds(10));
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.markUnknownBatchIfUnfinished(List.of(101L, 102L))).thenReturn(2);
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        UnknownTraceReconciler reconciler = new UnknownTraceReconciler(
                mapper, artifacts, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));

        int reconciled = reconciler.reconcileBatch(List.of(expired1, expired2, active));

        assertEquals(2, reconciled);
        verify(mapper).markUnknownBatchIfUnfinished(List.of(101L, 102L));
        verify(mapper, never()).markUnknownIfUnfinished(anyLong());
        assertEquals("UNKNOWN", expired1.getTraceStatus());
        assertEquals("UNKNOWN", expired2.getTraceStatus());
        assertEquals("RUNNING", active.getTraceStatus());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void batchCasConflictReturnsPersistedTerminalStateWithoutGuessing(int updated) {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog first = unfinished(101L, "orders", "5", now.minusSeconds(80));
        YcExecLog second = unfinished(102L, "orders", "5", now.minusSeconds(80));
        YcExecLog completed = unfinished(101L, "orders", "5", now.minusSeconds(80));
        completed.setTraceStatus("COMPLETE"); completed.setSuccess(1);
        completed.setResponseJson("{\"accepted\":true}");
        completed.setEndTime(Date.from(now)); completed.setDurationMs(80_000L);
        completed.setLastEventSequence(8L);
        YcExecLog other = unfinished(102L, "orders", "5", now.minusSeconds(80));
        other.setTraceStatus(updated == 1 ? "UNKNOWN" : "INCOMPLETE");
        other.setSuccess(updated == 1 ? null : 0);
        other.setErrorMsg(updated == 1 ? null : "YC-EXEC-TIMEOUT");
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.markUnknownBatchIfUnfinished(List.of(101L, 102L))).thenReturn(updated);
        when(mapper.selectByIds(List.of(101L, 102L))).thenReturn(List.of(completed, other));
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        var reconciler = new UnknownTraceReconciler(mapper, artifacts,
                Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));

        assertEquals(updated, reconciler.reconcileBatch(List.of(first, second)));

        assertAll(
                () -> assertEquals("COMPLETE", first.getTraceStatus()),
                () -> assertEquals(1, first.getSuccess()),
                () -> assertEquals(completed.getResponseJson(), first.getResponseJson()),
                () -> assertEquals(completed.getEndTime(), first.getEndTime()),
                () -> assertEquals(80_000L, first.getDurationMs()),
                () -> assertEquals(8L, first.getLastEventSequence()),
                () -> assertEquals(other.getTraceStatus(), second.getTraceStatus()),
                () -> assertEquals(other.getSuccess(), second.getSuccess()),
                () -> assertEquals(other.getErrorMsg(), second.getErrorMsg()));
    }

    @Test
    void singleCasConflictRefreshesTheCompletedRecord() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        YcExecLog record = unfinished(101L, "orders", "5", now.minusSeconds(80));
        YcExecLog completed = unfinished(101L, "orders", "5", now.minusSeconds(80));
        completed.setTraceStatus("COMPLETE"); completed.setSuccess(1);
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.selectByIds(List.of(101L))).thenReturn(List.of(completed));
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        var reconciler = new UnknownTraceReconciler(mapper, artifacts,
                Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));

        assertFalse(reconciler.reconcile(record));
        assertEquals("COMPLETE", record.getTraceStatus());
        assertEquals(1, record.getSuccess());
    }

    @Test
    void failedConflictRefreshNeverInventsUnknownOrRepeatsTheUpdate() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        var records = List.of(unfinished(101L, "orders", "5", now.minusSeconds(80)),
                unfinished(102L, "orders", "5", now.minusSeconds(80)));
        YcExecLogMapper mapper = mock(YcExecLogMapper.class);
        when(mapper.markUnknownBatchIfUnfinished(List.of(101L, 102L))).thenReturn(1);
        when(mapper.selectByIds(List.of(101L, 102L))).thenThrow(new IllegalStateException("read failed"));
        PublishedArtifactLoader artifacts = mock(PublishedArtifactLoader.class);
        when(artifacts.loadExactDocument("orders", "5")).thenReturn(document(60_000));
        var reconciler = new UnknownTraceReconciler(mapper, artifacts,
                Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));

        assertEquals(1, reconciler.reconcileBatch(records));
        assertEquals(List.of("RUNNING", "RUNNING"), records.stream().map(YcExecLog::getTraceStatus).toList());
        verify(mapper, never()).markUnknownIfUnfinished(anyLong());
    }

    private static YcExecLog unfinished(
            long id, String chainCode, String version, Instant startedAt) {
        YcExecLog log = new YcExecLog(); log.setTenantId(1L);
        log.setId(id);
        log.setChainName(chainCode);
        log.setChainVersion(version);
        log.setTraceStatus("RUNNING");
        log.setStartTime(Date.from(startedAt));
        return log;
    }

    private static UnknownTraceReconciler batchReconciler(
            YcExecLogMapper mapper,
            PublishedArtifactLoader artifacts,
            Instant now,
            int batchSize
    ) {
        return assertDoesNotThrow(() -> batchConstructor().newInstance(
                mapper, artifacts, Clock.fixed(now, ZoneOffset.UTC),
                Duration.ofSeconds(5), batchSize));
    }

    private static java.lang.reflect.Constructor<UnknownTraceReconciler> batchConstructor()
            throws NoSuchMethodException {
        var constructor = UnknownTraceReconciler.class.getDeclaredConstructor(
                YcExecLogMapper.class, PublishedArtifactLoader.class,
                Clock.class, Duration.class, int.class);
        constructor.setAccessible(true);
        return constructor;
    }

    private static List<List<Object>> keysetCalls(YcExecLogMapper mapper) {
        List<List<Object>> calls = new ArrayList<>();
        mockingDetails(mapper).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName()
                        .equals("selectUnfinishedCandidates"))
                .forEach(invocation -> {
                    if (invocation.getArguments().length == 2) {
                        calls.add(List.of(invocation.getArgument(0), invocation.getArgument(1)));
                    } else {
                        calls.add(List.of());
                    }
                });
        return calls;
    }

    private static IrDocument document(long timeoutMs) {
        return new IrDocument("1.1", null, new ExecutionLimits(
                timeoutMs, 1_000, 16, 32, 10_000, 10 * 1024 * 1024), null);
    }
}
