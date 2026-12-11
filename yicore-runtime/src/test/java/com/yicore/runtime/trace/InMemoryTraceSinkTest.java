/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryTraceSinkTest {

    @Test
    void assignsOneGloballyMonotonicSequenceInConcurrentAcceptanceOrder() throws Exception {
        InMemoryTraceSink sink = new InMemoryTraceSink();
        int threads = 8;
        int perThread = 100;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int thread = 0; thread < threads; thread++) {
                int threadIndex = thread;
                executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int event = 0; event < perThread; event++) {
                        sink.accept(event(0, Map.of("source", threadIndex + ":" + event), null));
                    }
                    return null;
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        List<TraceEvent> events = sink.events();
        assertEquals(threads * perThread, events.size());
        Set<Object> sources = new HashSet<>();
        for (int index = 0; index < events.size(); index++) {
            assertEquals(index + 1L, events.get(index).sequence());
            sources.add(events.get(index).details().get("source"));
        }
        assertEquals(threads * perThread, sources.size());
        assertThrows(UnsupportedOperationException.class, events::clear);
    }

    @Test
    void traceEventOwnsImmutableRecursiveDetails() {
        List<Object> nested = new ArrayList<>(List.of("original"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("nested", nested);

        TraceEvent event = event(7, details, null);
        nested.set(0, "changed");

        assertEquals(List.of("original"), event.details().get("nested"));
        assertThrows(UnsupportedOperationException.class, () -> event.details().put("x", true));
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) event.details().get("nested")).add("x"));
    }

    @Test
    void recursivelyRedactsSensitiveKeysAndTruncatesStringsWithoutMutatingInput() {
        InMemoryTraceSink memory = new InMemoryTraceSink();
        RedactingTraceSink sink = new RedactingTraceSink(memory, 8);
        Map<String, Object> authorization = new LinkedHashMap<>();
        authorization.put("Authorization", "Bearer raw-value");
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("password", "plain-password");
        nested.put("accessToken", "plain-token");
        nested.put("client_secret", "plain-secret");
        nested.put("description", "1234567890");
        nested.put("list", List.of(authorization, "abcdefghijk"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("payload", nested);
        ExecutionError error = new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                "A deliberately long stable message",
                "node-a",
                "payment",
                ErrorCategory.COMPONENT,
                false,
                Map.of("refresh_token", "error-token", "safe", "123456789"),
                List.of()
        );

        sink.accept(event(99, details, error));

        TraceEvent accepted = memory.events().getFirst();
        Map<String, Object> redactedNested = (Map<String, Object>) accepted.details().get("payload");
        assertEquals(RedactingTraceSink.REDACTED, redactedNested.get("password"));
        assertEquals(RedactingTraceSink.REDACTED, redactedNested.get("accessToken"));
        assertEquals(RedactingTraceSink.REDACTED, redactedNested.get("client_secret"));
        assertEquals("12345678", redactedNested.get("description"));
        List<Object> redactedList = (List<Object>) redactedNested.get("list");
        assertEquals(RedactingTraceSink.REDACTED,
                ((Map<String, Object>) redactedList.getFirst()).get("Authorization"));
        assertEquals("abcdefgh", redactedList.get(1));
        assertEquals(RedactingTraceSink.REDACTED, accepted.error().details().get("refresh_token"));
        assertEquals("12345678", accepted.error().details().get("safe"));
        assertEquals("A delibe", accepted.error().message());
        assertEquals("plain-password", nested.get("password"));
        assertEquals(1L, accepted.sequence());
    }

    @Test
    void redactsNestedSensitiveFieldsInsideSuppressedErrors() {
        InMemoryTraceSink memory = new InMemoryTraceSink();
        RedactingTraceSink sink = new RedactingTraceSink(memory, 32);
        ExecutionError suppressed = new ExecutionError(
                ErrorCodes.COMPONENT_FAILED,
                "suppressed",
                "node-b",
                "payment",
                ErrorCategory.COMPONENT,
                false,
                Map.of("authorizationHeader", "raw"),
                List.of()
        );
        ExecutionError primary = new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                "primary",
                "node-a",
                null,
                ErrorCategory.INTERNAL,
                false,
                Map.of(),
                List.of(suppressed)
        );

        sink.accept(event(0, Map.of(), primary));

        assertEquals(RedactingTraceSink.REDACTED,
                memory.events().getFirst().error().suppressedErrors().getFirst()
                        .details().get("authorizationHeader"));
    }

    @Test
    void traceEventRejectsUnsupportedValuesBeforeRedaction() {
        List<Object> unsupported = List.of(
                new IllegalStateException("implementation detail"),
                IllegalStateException.class,
                new HashSet<>(List.of("value")),
                Instant.EPOCH,
                new Object()
        );

        unsupported.forEach(value -> assertThrows(IllegalArgumentException.class,
                () -> event(0, Map.of("nested", List.of(Map.of("value", value))), null)));
    }

    @Test
    void traceEventRejectsContainerCyclesWithControlledSanitizedErrors() {
        List<Object> selfList = new ArrayList<>();
        selfList.add(selfList);

        Map<String, Object> selfMap = new LinkedHashMap<>();
        selfMap.put("self", selfMap);

        Map<String, Object> mutualMap = new LinkedHashMap<>();
        List<Object> mutualList = new ArrayList<>();
        mutualMap.put("list", mutualList);
        mutualList.add(mutualMap);

        Object[] selfArray = new Object[1];
        selfArray[0] = selfArray;

        assertControlledDetailsRejection(Map.of("value", selfList),
                "Plain JSON value contains a cyclic container reference");
        assertControlledDetailsRejection(selfMap,
                "Plain JSON value contains a cyclic container reference");
        assertControlledDetailsRejection(Map.of("value", mutualMap),
                "Plain JSON value contains a cyclic container reference");
        assertControlledDetailsRejection(Map.of("value", selfArray),
                "Plain JSON value contains a cyclic container reference");
    }

    @Test
    void traceEventAcceptsSharedAliasesAndOwnsBothCopies() {
        Map<String, Object> shared = new LinkedHashMap<>();
        shared.put("name", "original");

        TraceEvent event = event(0, Map.of("left", shared, "right", shared), null);
        shared.put("name", "changed");

        assertEquals(Map.of("name", "original"), event.details().get("left"));
        assertEquals(Map.of("name", "original"), event.details().get("right"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) event.details().get("left")).put("extra", true));
    }

    @Test
    void traceEventEnforcesPlainJsonDepthBoundary() {
        event(0, Map.of("child", nestedMaps(127)), null);

        assertControlledDetailsRejection(
                Map.of("child", nestedMaps(128)),
                "Plain JSON value exceeds maximum nesting depth of 128"
        );
    }

    @Test
    void recursivelyRedactsSensitiveMapsInsideNestedListsAndPreservesNull() {
        InMemoryTraceSink memory = new InMemoryTraceSink();
        RedactingTraceSink sink = new RedactingTraceSink(memory, 8);
        Map<String, Object> sensitive = new LinkedHashMap<>();
        sensitive.put("PASSWORD", "visible-secret");
        sensitive.put("description", "123456789");
        List<Object> nested = new ArrayList<>();
        nested.add(sensitive);
        nested.add(null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("items", nested);
        details.put("nullable", null);

        sink.accept(event(0, details, null));

        TraceEvent accepted = memory.events().getFirst();
        List<Object> acceptedItems = (List<Object>) accepted.details().get("items");
        Map<String, Object> acceptedSensitive = (Map<String, Object>) acceptedItems.getFirst();
        assertEquals(RedactingTraceSink.REDACTED, acceptedSensitive.get("PASSWORD"));
        assertEquals("12345678", acceptedSensitive.get("description"));
        assertEquals(null, acceptedItems.get(1));
        assertEquals(null, accepted.details().get("nullable"));
        assertEquals("visible-secret", sensitive.get("PASSWORD"));
        assertThrows(UnsupportedOperationException.class, () -> acceptedItems.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> acceptedSensitive.put("x", true));
    }

    @Test
    void traceEventConvertsArraysToImmutableLists() {
        String[] aliases = {"original"};
        TraceEvent event = event(0, Map.of("array", aliases), null);
        aliases[0] = "changed";

        assertEquals(List.of("original"), event.details().get("array"));
        assertThrows(UnsupportedOperationException.class,
                () -> ((List<Object>) event.details().get("array")).add("x"));
    }

    @Test
    void validatesMaximumStringLength() {
        assertThrows(IllegalArgumentException.class,
                () -> new RedactingTraceSink(new InMemoryTraceSink(), 0));
        assertThrows(NullPointerException.class,
                () -> new RedactingTraceSink(null, 10));
    }

    @Test
    void exposesTraceTypesNeededByLaterInterpreterStages() {
        assertEquals(List.of(
                        TraceEventType.CHAIN_STARTED,
                        TraceEventType.CHAIN_FINISHED,
                        TraceEventType.NODE_STARTED,
                        TraceEventType.NODE_SUCCEEDED,
                        TraceEventType.NODE_FAILED,
                        TraceEventType.NODE_INPUT,
                        TraceEventType.NODE_OUTPUT,
                        TraceEventType.DECISION_EVALUATED,
                        TraceEventType.ATTEMPT_STARTED,
                        TraceEventType.ATTEMPT_FINISHED,
                        TraceEventType.BRANCH_STARTED,
                        TraceEventType.BRANCH_FINISHED,
                        TraceEventType.LOOP_ITERATION_STARTED,
                        TraceEventType.LOOP_ITERATION_FINISHED,
                        TraceEventType.SCRIPT_PROCESS_STARTED,
                        TraceEventType.SCRIPT_PROCESS_FINISHED,
                        TraceEventType.CONTEXT_PATCH_APPLIED),
                List.of(TraceEventType.values()));
    }

    @Test
    void noopSinkAcceptsEvents() {
        TraceSink.noop().accept(event(0, Map.of(), null));
        assertFalse(false);
    }

    private static Object nestedMaps(int depth) {
        Object value = "leaf";
        for (int level = 0; level < depth; level++) {
            value = Map.of("child", value);
        }
        return value;
    }

    private static void assertControlledDetailsRejection(
            Map<String, Object> details,
            String expectedMessage
    ) {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> event(0, details, null)
        );
        assertEquals(expectedMessage, exception.getMessage());
        assertFalse(exception.getMessage().contains("java."));
        assertFalse(exception.getMessage().contains("StackOverflowError"));
        assertFalse(exception.getMessage().contains("PlainJsonValues"));
        assertFalse(exception.getMessage().contains("\n"));
    }

    private static TraceEvent event(long sequence, Map<String, Object> details, ExecutionError error) {
        return new TraceEvent(
                sequence,
                TraceEventType.NODE_STARTED,
                "execution-1",
                "order",
                "1.0.0",
                "node-a",
                Instant.parse("2026-07-28T10:00:00Z"),
                1,
                12L,
                details,
                error
        );
    }
}
