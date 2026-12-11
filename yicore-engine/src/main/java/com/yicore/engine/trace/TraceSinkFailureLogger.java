/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * TraceSink 失败可观测装饰器：runtime 的 {@code SequencedTraceSink} 依设计吞掉外部 sink
 * 的异常（观测者不得改变执行语义），但持续失败必须留下痕迹，否则轨迹会静默丢失。
 * 本装饰器在异常被吞前记录：首次失败 WARN 带堆栈，之后每 {@value #LOG_THROTTLE_MS} 毫秒
 * 至多一条 WARN（含累计失败数），避免 DB 故障时日志风暴。
 */
public final class TraceSinkFailureLogger implements TraceSink {
    private static final Logger log = LoggerFactory.getLogger(TraceSinkFailureLogger.class);
    private static final long LOG_THROTTLE_MS = 30_000L;

    private final TraceSink delegate;
    private final long execId;
    private final AtomicLong failures = new AtomicLong();
    private volatile long lastLoggedAt;

    public TraceSinkFailureLogger(TraceSink delegate, long execId) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.execId = execId;
    }

    @Override
    public void accept(TraceEvent event) {
        try {
            delegate.accept(event);
        } catch (RuntimeException failure) {
            reportFailure(event, failure);
            throw failure;
        }
    }

    private void reportFailure(TraceEvent event, RuntimeException failure) {
        long count = failures.incrementAndGet();
        long now = System.currentTimeMillis();
        if (count == 1 || now - lastLoggedAt >= LOG_THROTTLE_MS) {
            lastLoggedAt = now;
            log.warn("轨迹写库失败（execId={}, type={}，累计 {} 次）：{}",
                    execId, event.type(), count, failure.toString(), failure);
        }
    }

    /** 本次执行累计的轨迹写失败次数，供测试与健康检查读取。 */
    public long failureCount() {
        return failures.get();
    }
}
