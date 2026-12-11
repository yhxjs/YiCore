/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import org.apache.ibatis.annotations.Insert;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DatabaseTraceSinkTest {
    @Test
    void mapsEveryRuntimeEventFieldToOrderedStepsAndDeduplicatesSequence() throws Exception {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class);
        when(mapper.insertBatchBySequenceIfAbsent(any())).thenReturn(1);
        ObjectMapper json = new ObjectMapper();
        TraceSession session = new DatabaseTraceSink(mapper, json, new TraceWorkspaceProperties())
                .open(11L, "trace-11");
        TraceEventType[] eventTypes = TraceEventType.values();
        assertEquals(17, eventTypes.length);

        for (int sequence = 1; sequence <= eventTypes.length; sequence++) {
            TraceEventType type = eventTypes[sequence - 1];
            session.accept(event("trace-11", sequence, type, null));
        }
        session.accept(event("trace-11", 1, TraceEventType.CHAIN_STARTED, null));

        // 满批事件先落库，终态读取再写入余下事件。
        assertEquals(eventTypes.length, session.lastEventSequence());
        assertFalse(session.incomplete());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<YcExecStep>> batchCaptor =
                ArgumentCaptor.forClass((Class<List<YcExecStep>>) (Class<?>) List.class);
        verify(mapper, org.mockito.Mockito.times(2))
                .insertBatchBySequenceIfAbsent(batchCaptor.capture());
        List<YcExecStep> inserted = batchCaptor.getAllValues().stream()
                .flatMap(List::stream)
                .toList();
        assertEquals(eventTypes.length, inserted.size());
        for (int index = 0; index < eventTypes.length; index++) {
            int sequence = index + 1;
            TraceEventType type = eventTypes[index];
            YcExecStep step = inserted.get(index);
            assertEquals(11L, step.getExecId());
            assertEquals("trace-11", step.getTraceId());
            assertEquals(sequence, step.getStepOrder());
            assertEquals(type.name(), step.getEventType());
            assertEquals(sequence, step.getAttempt());
            assertEquals("orders", step.getChainCode());
            assertEquals("5", step.getChainVersion());
            assertEquals("node-" + sequence, step.getNodeId());
            assertEquals("COMPONENT", step.getNodeType());
            assertEquals(Date.from(Instant.EPOCH.plusSeconds(sequence)), step.getStartTime());
            assertEquals(step.getStartTime(), step.getEndTime());
            assertEquals(sequence * 10L, step.getDurationMs());
            assertEquals(expectedSuccess(type), step.getSuccess());
            var detail = json.readTree(step.getDetailJson());
            assertEquals(type.name(), detail.path("detailValue").asText());
            assertEquals("[REDACTED]", detail.path("secret").asText());
        }
    }

    @Test
    void persistenceFailureMarksSessionIncompleteWithoutChangingRuntimeFlow() {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class);
        when(mapper.insertBatchBySequenceIfAbsent(any()))
                .thenThrow(new IllegalStateException("db down"));
        TraceSession session = perEventSession(mapper, 12L, "trace-12");

        session.accept(event("trace-12", 1, TraceEventType.NODE_FAILED,
                new ExecutionError("YC-RUNTIME", "internal failure", ErrorCategory.INTERNAL)));

        assertTrue(session.incomplete());
        assertEquals(0L, session.lastEventSequence());
    }

    @Test
    void blockedMapperDoesNotKeepCallerPastExecutionBudget() throws Exception {
        CountDownLatch startedWrite = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        YcExecStepMapper mapper = mock(YcExecStepMapper.class, invocation -> {
            if (persistenceMethod(invocation.getMethod().getName())) {
                startedWrite.countDown();
                try {
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
                    while (release.getCount() > 0 && System.nanoTime() < deadline) {
                        try {
                            release.await(50, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException ignored) {
                            // Simulate a database call that ignores cancellation.
                        }
                    }
                    return 1;
                } finally {
                    finished.countDown();
                }
            }
            return Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        TraceSession session = perEventSession(mapper, 22L, "trace-22", 300);

        long started = System.nanoTime();
        try {
            session.accept(event("trace-22", 1, TraceEventType.CHAIN_STARTED, null));
            assertEquals(0L, startedWrite.getCount());
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 750);
            assertTrue(session.incomplete());
            assertEquals(0L, session.lastEventSequence());
        } finally {
            release.countDown();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void sanitizesCredentialsExceptionClassAndStackFromPersistedError() {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class);
        when(mapper.insertBatchBySequenceIfAbsent(any())).thenReturn(1);
        TraceSession session = perEventSession(mapper, 13L, "trace-13");
        ExecutionError error = new ExecutionError(
                "YC-RUNTIME",
                "java.lang.IllegalStateException: password=clear-secret token=clear-token\n"
                        + "\tat com.example.Worker.run(Worker.java:10)",
                ErrorCategory.INTERNAL);

        session.accept(event("trace-13", 1, TraceEventType.NODE_FAILED, error));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<YcExecStep>> batch = ArgumentCaptor.forClass(
                (Class<List<YcExecStep>>) (Class<?>) List.class);
        verify(mapper).insertBatchBySequenceIfAbsent(batch.capture());
        String errorMsg = batch.getValue().get(0).getErrorMsg();
        assertFalse(errorMsg.contains("clear-secret"));
        assertFalse(errorMsg.contains("clear-token"));
        assertFalse(errorMsg.contains("IllegalStateException"));
        assertFalse(errorMsg.contains("Worker.java"));
    }

    @Test
    void transientFailureAllowsSameSessionSequenceReplay() {
        AtomicInteger calls = new AtomicInteger();
        YcExecStepMapper mapper = mock(YcExecStepMapper.class, invocation -> {
            if (persistenceMethod(invocation.getMethod().getName())) {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("temporary database failure");
                }
                return 1;
            }
            return Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        TraceSession session = perEventSession(mapper, 14L, "trace-14");
        TraceEvent event = event("trace-14", 1, TraceEventType.CHAIN_STARTED, null);

        session.accept(event);
        session.accept(event);

        assertEquals(2, calls.get());
        assertEquals(1L, session.lastEventSequence());
        assertTrue(session.incomplete());
    }

    @Test
    void databaseDuplicateIsSuccessfulAcrossTraceSessions() {
        AtomicBoolean persisted = new AtomicBoolean();
        YcExecStepMapper mapper = mock(YcExecStepMapper.class, invocation -> {
            String method = invocation.getMethod().getName();
            if ("insert".equals(method)) {
                if (!persisted.compareAndSet(false, true)) {
                    throw new DuplicateKeyException("duplicate exec sequence");
                }
                return 1;
            }
            if ("insertBatchBySequenceIfAbsent".equals(method)) {
                return persisted.compareAndSet(false, true) ? 1 : 0;
            }
            return Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        TraceEvent event = event("trace-15", 1, TraceEventType.CHAIN_STARTED, null);
        TraceSession first = new DatabaseTraceSink(mapper, new ObjectMapper(), new TraceWorkspaceProperties())
                .open(15L, "trace-15");
        TraceSession replay = new DatabaseTraceSink(mapper, new ObjectMapper(), new TraceWorkspaceProperties())
                .open(15L, "trace-15");

        first.accept(event);
        replay.accept(event);

        assertFalse(first.incomplete());
        assertFalse(replay.incomplete());
        assertEquals(1L, first.lastEventSequence());
        assertEquals(1L, replay.lastEventSequence());
    }

    @Test
    void mapperAffectedRowsTwoIsAnIdempotentSuccess() {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class, invocation ->
                persistenceMethod(invocation.getMethod().getName())
                        ? 2 : Answers.RETURNS_DEFAULTS.answer(invocation));
        TraceSession session = perEventSession(mapper, 16L, "trace-16");

        session.accept(event("trace-16", 1, TraceEventType.CHAIN_STARTED, null));

        assertFalse(session.incomplete());
        assertEquals(1L, session.lastEventSequence());
    }

    @Test
    void negativeMapperResultMarksSessionIncomplete() {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class, invocation ->
                persistenceMethod(invocation.getMethod().getName())
                        ? -1 : Answers.RETURNS_DEFAULTS.answer(invocation));
        TraceSession session = perEventSession(mapper, 17L, "trace-17");

        session.accept(event("trace-17", 1, TraceEventType.CHAIN_STARTED, null));

        assertTrue(session.incomplete());
        assertEquals(0L, session.lastEventSequence());
    }

    @Test
    void mapperUsesAtomicDuplicateKeyUpdateWithoutInsertIgnore() {
        Method method = assertDoesNotThrow(() -> YcExecStepMapper.class
                .getMethod("insertBySequenceIfAbsent", YcExecStep.class));
        Insert insert = method.getAnnotation(Insert.class);

        assertNotNull(insert);
        String sql = String.join(" ", insert.value()).toUpperCase();
        assertTrue(sql.contains("ON DUPLICATE KEY UPDATE"));
        assertFalse(sql.contains("INSERT IGNORE"));
        assertTrue(sql.contains("EXEC_ID"));
        assertTrue(sql.contains("STEP_ORDER"));
    }

    @Test
    void nonFatalThrowableMarksSessionIncompleteWithoutEscaping() {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class);
        when(mapper.insertBatchBySequenceIfAbsent(any()))
                .thenThrow(new AssertionError("observer failure"));
        TraceSession session = perEventSession(mapper, 18L, "trace-18");

        assertDoesNotThrow(() -> session.accept(
                event("trace-18", 1, TraceEventType.CHAIN_STARTED, null)));
        assertTrue(session.incomplete());
        assertEquals(0L, session.lastEventSequence());
    }

    @Test
    @SuppressWarnings("removal")
    void fatalThrowablesEscapeTraceSession() {
        assertFatalEscapes(new OutOfMemoryError("out of memory"), 19L);
        assertFatalEscapes(new ThreadDeath(), 20L);
        assertFatalEscapes(new NoClassDefFoundError("linkage failure"), 21L);
    }

    private static TraceEvent event(
            String traceId, long sequence, TraceEventType type, ExecutionError error) {
        return new TraceEvent(sequence, type, traceId, "orders", "5", "node-" + sequence,
                Instant.EPOCH.plusSeconds(sequence), (int) sequence, sequence * 10,
                Map.of("nodeType", "COMPONENT", "detailValue", type.name(), "secret", "x"),
                error);
    }

    private static Integer expectedSuccess(TraceEventType type) {
        return switch (type) {
            case NODE_FAILED -> 0;
            case CHAIN_FINISHED, NODE_SUCCEEDED, ATTEMPT_FINISHED,
                    BRANCH_FINISHED, LOOP_ITERATION_FINISHED,
                    SCRIPT_PROCESS_FINISHED, CONTEXT_PATCH_APPLIED -> 1;
            default -> null;
        };
    }

    private static boolean persistenceMethod(String methodName) {
        return "insert".equals(methodName)
                || "insertBySequenceIfAbsent".equals(methodName)
                || "insertBatchBySequenceIfAbsent".equals(methodName);
    }

    /** 每事件落库模式（batch=1）：单条失败语义测试沿用逐行契约。 */
    private static TraceSession perEventSession(YcExecStepMapper mapper, long execId, String traceId) {
        return new DatabaseTraceSink(mapper, new ObjectMapper(), new TraceWorkspaceProperties())
                .open(execId, traceId, com.yicore.runtime.ir.ExecutionLimits.defaults().timeoutMs(), 1);
    }

    private static TraceSession perEventSession(YcExecStepMapper mapper, long execId, String traceId, long timeoutMs) {
        return new DatabaseTraceSink(mapper, new ObjectMapper(), new TraceWorkspaceProperties())
                .open(execId, traceId, timeoutMs, 1);
    }

    private static void assertFatalEscapes(Error fatal, long execId) {
        YcExecStepMapper mapper = mock(YcExecStepMapper.class);
        when(mapper.insertBatchBySequenceIfAbsent(any())).thenThrow(fatal);
        String traceId = "trace-" + execId;
        TraceSession session = perEventSession(mapper, execId, traceId);

        Error thrown = assertThrows(Error.class, () -> session.accept(
                event(traceId, 1, TraceEventType.CHAIN_STARTED, null)));
        assertSame(fatal, thrown);
    }
}
