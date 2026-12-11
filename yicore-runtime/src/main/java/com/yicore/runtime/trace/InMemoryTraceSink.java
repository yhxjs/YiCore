/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.trace;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 调试用内存轨迹 sink：事件累积在内存列表中，容量有上界（默认 {@value #DEFAULT_MAX_EVENTS} 条），
 * 超界后丢弃后续事件并置 {@link #truncated()}，避免长链执行内存无界增长。
 * 生产路径应使用有界返回语义的 {@link SequencedTraceSink} 包装。
 */
public final class InMemoryTraceSink implements TraceSink {
    private static final int DEFAULT_MAX_EVENTS = 10_000;

    private final AtomicLong sequence = new AtomicLong();
    private final List<TraceEvent> events = new ArrayList<>();
    private final int maxEvents;
    private boolean truncated;

    public InMemoryTraceSink() {
        this(DEFAULT_MAX_EVENTS);
    }

    public InMemoryTraceSink(int maxEvents) {
        this.maxEvents = Math.max(1, maxEvents);
    }

    @Override
    public synchronized void accept(TraceEvent event) {
        Objects.requireNonNull(event, "event");
        if (events.size() >= maxEvents) {
            truncated = true;
            return;
        }
        events.add(event.withSequence(sequence.incrementAndGet()));
    }

    public synchronized List<TraceEvent> events() {
        return List.copyOf(events);
    }

    public synchronized boolean truncated() {
        return truncated;
    }
}
