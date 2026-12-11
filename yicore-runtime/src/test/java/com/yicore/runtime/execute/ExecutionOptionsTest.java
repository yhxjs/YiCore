/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.InMemoryTraceSink;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionOptionsTest {

    @Test
    void providesImmutableSensibleDefaults() {
        ExecutionOptions options = ExecutionOptions.defaults();

        assertNull(options.executionId());
        assertNotNull(options.traceSink());
        assertNotNull(options.cancellationSource());
        assertSame(options.cancellationSource().token(), options.cancellationToken());
        assertNotNull(options.clock());
        assertNull(options.executor());
        assertNull(options.limitsOverride());
        options.cancellationSource().cancel("stop");
        assertTrue(options.cancellationToken().isCancelled());
    }

    @Test
    void addsExecutionIdWithoutReplacingRuntimeServices() {
        ExecutionOptions defaults = ExecutionOptions.defaults();

        ExecutionOptions identified = defaults.withExecutionId("trace-42");

        assertEquals("trace-42", identified.executionId());
        assertSame(defaults.traceSink(), identified.traceSink());
        assertSame(defaults.cancellationSource(), identified.cancellationSource());
        assertSame(defaults.clock(), identified.clock());
        assertSame(defaults.executor(), identified.executor());
        assertSame(defaults.limitsOverride(), identified.limitsOverride());
        assertNull(defaults.executionId());
    }

    @Test
    void carriesInjectedRuntimeServicesAndLimitOverrides() {
        InMemoryTraceSink trace = new InMemoryTraceSink();
        CancellationSource cancellation = new CancellationSource();
        Clock clock = Clock.fixed(Instant.parse("2026-07-28T10:00:00Z"), ZoneOffset.UTC);
        Executor executor = Runnable::run;
        ExecutionLimits limits = new ExecutionLimits(1_000, 10, 2, 3, 100, 1_024);

        ExecutionOptions options = new ExecutionOptions(null, trace, cancellation, clock, executor, limits);

        assertSame(trace, options.traceSink());
        assertSame(cancellation, options.cancellationSource());
        assertSame(cancellation.token(), options.cancellationToken());
        assertSame(clock, options.clock());
        assertSame(executor, options.executor());
        assertSame(limits, options.limitsOverride());
        assertThrows(NullPointerException.class,
                () -> new ExecutionOptions(null, null, cancellation, clock, executor, limits));
    }

    @Test
    void executionResultOwnsImmutableRecursiveOutputAndTraceList() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("items", new java.util.ArrayList<>(List.of("original")));
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("result", nested);
        ExecutionError error = new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                "Stable internal error",
                null,
                null,
                ErrorCategory.INTERNAL,
                false,
                Map.of(),
                List.of()
        );
        List<com.yicore.runtime.trace.TraceEvent> trace = new java.util.ArrayList<>();

        ExecutionResult result = new ExecutionResult(
                "execution-1",
                "order",
                "1.0.0",
                ExecutionStatus.FAILED,
                output,
                error,
                trace,
                12L,
                false
        );
        ((List<Object>) nested.get("items")).set(0, "changed");
        output.put("late", true);

        assertEquals(Map.of("result", Map.of("items", List.of("original"))), result.output());
        assertSame(error, result.error());
        assertTrue(result.trace().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.output().put("x", true));
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) result.output().get("result")).put("x", true));
        assertThrows(UnsupportedOperationException.class, () -> result.trace().clear());
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionResult("e", "c", "v", ExecutionStatus.SUCCEEDED,
                        Map.of(), null, List.of(), -1, false));
    }

    @Test
    void exposesExactExecutionStatuses() {
        assertEquals(List.of(
                        ExecutionStatus.SUCCEEDED,
                        ExecutionStatus.FAILED,
                        ExecutionStatus.CANCELLED,
                        ExecutionStatus.TIMED_OUT,
                        ExecutionStatus.HALTED),
                List.of(ExecutionStatus.values()));
    }
}
