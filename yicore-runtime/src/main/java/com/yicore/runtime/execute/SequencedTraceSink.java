/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.yicore.runtime.execute.RuntimeExecutionSupport.rethrowIfFatal;

final class SequencedTraceSink implements TraceSink {
    private static final int MAX_RETURNED_EVENTS = 1000;
    // 单个事件字段（details 值/错误消息等）的字符上限：事件条数有界但单条负载原本
    // 无上限，worker 错误消息等外部输入可拖垮内存轨迹与下游日志管道。
    private static final int MAX_FIELD_CHARS = 8192;
    private static final String TRUNCATION_SUFFIX = "…[truncated]";
    private final TraceSink external;
    private final int limit;
    private final List<TraceEvent> events = new ArrayList<>();
    private long sequence;
    private boolean truncated;

    SequencedTraceSink(TraceSink external) {
        this(external, MAX_RETURNED_EVENTS);
    }

    SequencedTraceSink(TraceSink external, int limit) {
        this.external = Objects.requireNonNull(external, "external");
        if (limit <= 0) {
            throw new IllegalArgumentException("trace event limit must be positive");
        }
        this.limit = limit;
    }

    @Override
    public synchronized void accept(TraceEvent event) {
        TraceEvent sequenced = Objects.requireNonNull(event, "event")
                .withSequence(++sequence);
        TraceEvent bounded = bounded(sequenced);
        if (events.size() < limit) {
            events.add(bounded);
        } else {
            truncated = true;
            if (bounded.type() == TraceEventType.CHAIN_FINISHED) {
                events.set(events.size() - 1, bounded);
            }
        }
        try {
            external.accept(bounded);
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            // Trace observers cannot change chain execution semantics.
        }
    }

    synchronized List<TraceEvent> events() {
        return List.copyOf(events);
    }

    synchronized boolean truncated() {
        return truncated;
    }

    private static TraceEvent bounded(TraceEvent event) {
        Map<String, Object> details = boundedMap(event.details());
        ExecutionError error = event.error() == null ? null : boundedError(event.error());
        if (details == event.details() && error == event.error()) {
            return event;
        }
        return new TraceEvent(
                event.sequence(),
                event.type(),
                event.executionId(),
                event.chainCode(),
                event.chainVersion(),
                event.nodeId(),
                event.timestamp(),
                event.attempt(),
                event.durationMs(),
                details,
                error
        );
    }

    private static ExecutionError boundedError(ExecutionError error) {
        String message = truncate(error.message());
        Map<String, Object> details = boundedMap(error.details());
        List<ExecutionError> suppressed = error.suppressedErrors();
        List<ExecutionError> boundedSuppressed = null;
        for (int index = 0; index < suppressed.size(); index++) {
            ExecutionError boundedNested = boundedError(suppressed.get(index));
            if (boundedNested != suppressed.get(index) && boundedSuppressed == null) {
                boundedSuppressed = new ArrayList<>(suppressed);
            }
            if (boundedSuppressed != null) {
                boundedSuppressed.set(index, boundedNested);
            }
        }
        if (message == error.message() && details == error.details() && boundedSuppressed == null) {
            return error;
        }
        return new ExecutionError(
                error.code(),
                message,
                error.nodeId(),
                error.componentCode(),
                error.category(),
                error.retryable(),
                details,
                boundedSuppressed == null ? suppressed : boundedSuppressed
        );
    }

    private static Map<String, Object> boundedMap(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return details;
        }
        Map<String, Object> copy = null;
        for (Map.Entry<String, Object> entry : details.entrySet()) {
            Object boundedEntry = boundedValue(entry.getValue());
            if (boundedEntry != entry.getValue() && copy == null) {
                copy = new LinkedHashMap<>(details);
            }
            if (copy != null) {
                copy.put(entry.getKey(), boundedEntry);
            }
        }
        return copy == null ? details : copy;
    }

    private static Object boundedValue(Object value) {
        if (value instanceof String string) {
            String truncated = truncate(string);
            return truncated == string ? value : truncated;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> converted = null;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object boundedEntry = boundedValue(entry.getValue());
                if (boundedEntry != entry.getValue() && converted == null) {
                    converted = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> prior : map.entrySet()) {
                        if (prior == entry) {
                            break;
                        }
                        converted.put(Objects.toString(prior.getKey()), prior.getValue());
                    }
                }
                if (converted != null) {
                    converted.put(Objects.toString(entry.getKey()), boundedEntry);
                }
            }
            return converted == null ? value : converted;
        }
        if (value instanceof List<?> list) {
            List<Object> converted = null;
            for (int index = 0; index < list.size(); index++) {
                Object boundedEntry = boundedValue(list.get(index));
                if (boundedEntry != list.get(index) && converted == null) {
                    converted = new ArrayList<>(list);
                }
                if (converted != null) {
                    converted.set(index, boundedEntry);
                }
            }
            return converted == null ? value : converted;
        }
        return value;
    }

    private static String truncate(String value) {
        if (value.length() <= MAX_FIELD_CHARS) {
            return value;
        }
        return value.substring(0, MAX_FIELD_CHARS) + TRUNCATION_SUFFIX;
    }
}
