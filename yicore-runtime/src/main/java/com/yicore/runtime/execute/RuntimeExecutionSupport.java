/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.runtime.value.PlainJsonValues;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

final class RuntimeExecutionSupport {
    static final String INTERNAL_MESSAGE = "Runtime execution failed";
    static final String UNSUPPORTED_MESSAGE = "Unsupported runtime node type";
    static final Object MISSING_RESULT_VALUE = new Object();

    private RuntimeExecutionSupport() {
    }

    static DefaultExecutionContext defaultContext(NodeExecutionContext context, String nodeId) {
        if (context.context() instanceof DefaultExecutionContext defaultContext) {
            return defaultContext;
        }
        throw new RuntimeFailure(internalFailure(INTERNAL_MESSAGE, nodeId));
    }

    static Map<String, Object> executionState(
            DefaultExecutionContext context,
            Map<String, Object> nodeResults
    ) {
        Map<String, Object> state = PlainJsonValues.mutableMapCopy(context.snapshot().values());
        state.put("nodeResults", PlainJsonValues.immutableMapCopy(nodeResults));
        return state;
    }

    static Object resultValue(Object value, String sourcePath) {
        if ("value".equals(sourcePath)) {
            return value;
        }
        if (sourcePath == null || sourcePath.isBlank()) {
            return MISSING_RESULT_VALUE;
        }
        Object current = value;
        for (String segment : sourcePath.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                if (!map.containsKey(segment)) {
                    return MISSING_RESULT_VALUE;
                }
                current = map.get(segment);
                continue;
            }
            if (current instanceof List<?> list) {
                int index;
                try {
                    index = Integer.parseInt(segment);
                } catch (NumberFormatException failure) {
                    return MISSING_RESULT_VALUE;
                }
                if (index < 0 || index >= list.size() || !Integer.toString(index).equals(segment)) {
                    return MISSING_RESULT_VALUE;
                }
                current = list.get(index);
                continue;
            }
            return MISSING_RESULT_VALUE;
        }
        return current;
    }

    static RuntimeFailure loopFailure(String nodeId) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_LOOP,
                "Loop value is invalid",
                nodeId,
                null,
                ErrorCategory.RUNTIME,
                false,
                Map.of(),
                List.of()
        ));
    }

    static RuntimeFailure conditionFailure(String nodeId) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_CONDITION,
                "Condition evaluation failed",
                nodeId,
                null,
                ErrorCategory.CONDITION,
                false,
                Map.of(),
                List.of()
        ));
    }

    static ExecutionStatus statusFor(ExecutionError error) {
        return switch (error.category()) {
            case CANCELLED -> ExecutionStatus.CANCELLED;
            case TIMEOUT -> ExecutionStatus.TIMED_OUT;
            default -> ErrorCodes.RUNTIME_HALTED.equals(error.code())
                    ? ExecutionStatus.HALTED
                    : ExecutionStatus.FAILED;
        };
    }

    static ExecutionError haltedFailure(HaltSignal signal) {
        return new ExecutionError(
                ErrorCodes.RUNTIME_HALTED,
                sanitizeHaltMessage(signal.haltMessage()),
                signal.sourceNodeId(),
                null,
                ErrorCategory.RUNTIME,
                false,
                Map.of("successful", false),
                signal.suppressedErrors()
        );
    }

    static RuntimeFailure verifiedRuntimeControlFailure(
            RuntimeFailure failure,
            NodeExecutionContext context,
            com.yicore.runtime.compile.CompiledNode node
    ) {
        if (ErrorCodes.RUNTIME_CANCELLED.equals(failure.code()) && context.cancellation().isCancelled()) {
            String reason = context.cancellation().reason();
            return new RuntimeFailure(new ExecutionError(
                    ErrorCodes.RUNTIME_CANCELLED,
                    reason == null || reason.isBlank() ? "Execution cancelled" : reason,
                    node.sourceNodeId(),
                    null,
                    ErrorCategory.CANCELLED,
                    false,
                    Map.of(),
                    List.of()
            ), failure);
        }
        if (ErrorCodes.RUNTIME_TIMEOUT.equals(failure.code()) && context.deadline().isExpired()) {
            return new RuntimeFailure(new ExecutionError(
                    ErrorCodes.RUNTIME_TIMEOUT,
                    "Execution deadline exceeded",
                    node.sourceNodeId(),
                    null,
                    ErrorCategory.TIMEOUT,
                    false,
                    Map.of(),
                    List.of()
            ), failure);
        }
        return null;
    }

    static RuntimeFailure interruptedAttemptFailure(
            NodeExecutionContext context,
            com.yicore.runtime.compile.CompiledNode node,
            Throwable cause
    ) {
        if (context.cancellation().isCancelled()) {
            try {
                context.cancellation().throwIfCancelled(node.sourceNodeId());
            } catch (RuntimeFailure failure) {
                return failure;
            }
        }
        return cancelledFailure(node.sourceNodeId(), "Node attempt interrupted", cause);
    }

    static RuntimeFailure cancelledFailure(String nodeId, String message, Throwable cause) {
        return new RuntimeFailure(new ExecutionError(
                ErrorCodes.RUNTIME_CANCELLED,
                message,
                nodeId,
                null,
                ErrorCategory.CANCELLED,
                false,
                Map.of(),
                List.of()
        ), cause);
    }

    private static String sanitizeHaltMessage(String message) {
        if (message == null || message.isBlank()) {
            return "Execution halted";
        }
        StringBuilder sanitized = new StringBuilder(Math.min(message.length(), 512));
        boolean pendingSpace = false;
        for (int index = 0; index < message.length() && sanitized.length() < 512; index++) {
            char value = message.charAt(index);
            if (Character.isISOControl(value) || Character.isWhitespace(value)) {
                pendingSpace = sanitized.length() > 0;
            } else {
                if (pendingSpace && sanitized.length() < 512) {
                    sanitized.append(' ');
                }
                sanitized.append(value);
                pendingSpace = false;
            }
        }
        return sanitized.isEmpty() ? "Execution halted" : sanitized.toString();
    }

    static ExecutionError internalFailure(String message, String nodeId) {
        return new ExecutionError(
                ErrorCodes.RUNTIME_INTERNAL,
                message,
                nodeId,
                null,
                ErrorCategory.INTERNAL,
                false,
                Map.of(),
                List.of()
        );
    }

    static TraceEvent event(
            com.yicore.runtime.trace.TraceEventType type,
            String executionId,
            CompiledChain chain,
            String nodeId,
            Instant timestamp,
            int attempt,
            long durationMs,
            Map<String, Object> details,
            ExecutionError error
    ) {
        return new TraceEvent(
                0,
                type,
                executionId,
                chain.code(),
                chain.version(),
                nodeId,
                timestamp,
                attempt,
                durationMs,
                details,
                error
        );
    }

    static void emit(TraceSink sink, TraceEvent event) {
        sink.accept(event);
    }

    static long elapsedMillis(long startedNanos) {
        return Math.max(0, Duration.ofNanos(System.nanoTime() - startedNanos).toMillis());
    }

    static Instant safeInstant(java.time.Clock clock) {
        try {
            return clock.instant();
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            return Instant.EPOCH;
        }
    }

    static void rethrowIfFatal(Throwable failure) {
        if (failure instanceof OutOfMemoryError
                || failure instanceof StackOverflowError
                || failure instanceof ThreadDeath
                || failure instanceof LinkageError) {
            throw (Error) failure;
        }
    }

    static void rejectOverlappingTargets(Iterable<String> targetPaths) {
        List<String> paths = java.util.stream.StreamSupport
                .stream(targetPaths.spliterator(), false)
                .toList();
        for (int left = 0; left < paths.size(); left++) {
            for (int right = left + 1; right < paths.size(); right++) {
                if (ContextPath.overlaps(paths.get(left), paths.get(right))) {
                    throw new IllegalArgumentException("Context targets overlap");
                }
            }
        }
    }

    static final class AttemptInfrastructureFailure extends RuntimeException {
        AttemptInfrastructureFailure(Throwable cause) {
            super(cause);
        }
    }

    static final class AttemptInterrupted extends RuntimeException {
        AttemptInterrupted(Throwable cause) {
            super(cause);
        }
    }
}
