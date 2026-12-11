/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import cn.hutool.core.util.IdUtil;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.mapper.YcExecStepMapper;
import com.yicore.runtime.ir.ExecutionLimits;
import com.yicore.runtime.trace.TraceEvent;
import com.yicore.runtime.trace.TraceEventType;
import com.yicore.runtime.trace.TraceSink;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Per-execution persistence state used directly as the Runtime trace sink. */
public final class TraceSession implements TraceSink {
    private static final Logger LOG = LoggerFactory.getLogger(TraceSession.class);
    /** 全局并发轨迹写库许可默认值：可用 {@code yicore.trace.max-concurrent-writes} 调整。 */
    static final int DEFAULT_MAX_CONCURRENT_WRITES = 8;
    /** 攒批阈值默认值：每 N 条事件一次 multi-row INSERT，摊薄同步写库往返。 */
    static final int DEFAULT_WRITE_BATCH_SIZE = 16;
    private final int writeBatchSize;
    /** JDBC 调用返回后才释放写入许可；等待与批写均受执行预算限制。 */
    private final Semaphore writePermits;

    private final long execId;
    private final String traceId;
    private final YcExecStepMapper steps;
    private final TraceDetailSanitizer sanitizer;
    private final long deadlineNanos;
    private boolean incomplete;
    // SequencedTraceSink forwards events in strictly increasing sequence order.
    private long lastEventSequence;
    /** 已接受（含缓冲中）的最大序号水位线：去重按它判断，失败时回滚以支持重放。 */
    private long bufferedSequence;
    private final List<YcExecStep> writeBuffer = new ArrayList<>(DEFAULT_WRITE_BATCH_SIZE);

    TraceSession(long execId, String traceId, YcExecStepMapper steps,
                 TraceDetailSanitizer sanitizer) {
        this(execId, traceId, steps, sanitizer, ExecutionLimits.defaults().timeoutMs());
    }

    TraceSession(long execId, String traceId, YcExecStepMapper steps,
                 TraceDetailSanitizer sanitizer, long timeoutMs) {
        this(execId, traceId, steps, sanitizer, timeoutMs, DEFAULT_WRITE_BATCH_SIZE,
                new Semaphore(DEFAULT_MAX_CONCURRENT_WRITES));
    }

    TraceSession(long execId, String traceId, YcExecStepMapper steps,
                 TraceDetailSanitizer sanitizer, long timeoutMs, int writeBatchSize) {
        this(execId, traceId, steps, sanitizer, timeoutMs, writeBatchSize,
                new Semaphore(DEFAULT_MAX_CONCURRENT_WRITES));
    }

    TraceSession(long execId, String traceId, YcExecStepMapper steps,
                 TraceDetailSanitizer sanitizer, long timeoutMs, int writeBatchSize,
                 Semaphore writePermits) {
        if (execId <= 0) {
            throw new IllegalArgumentException("execId must be positive");
        }
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId must not be blank");
        }
        if (timeoutMs <= 0 || timeoutMs > ExecutionLimits.hardMax().timeoutMs()) {
            throw new IllegalArgumentException("timeoutMs is outside execution limits");
        }
        this.execId = execId;
        this.traceId = traceId;
        this.steps = Objects.requireNonNull(steps, "steps");
        this.sanitizer = Objects.requireNonNull(sanitizer, "sanitizer");
        if (writeBatchSize <= 0) {
            throw new IllegalArgumentException("writeBatchSize must be positive");
        }
        this.writeBatchSize = writeBatchSize;
        this.writePermits = Objects.requireNonNull(writePermits, "writePermits");
        this.deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    @Override
    public synchronized void accept(TraceEvent event) {
        Objects.requireNonNull(event, "event");
        if (!traceId.equals(event.executionId()) || event.sequence() <= 0) {
            markIncomplete(event, "invalid event identity or sequence");
            return;
        }
        // 去重对照"已接受"水位线（缓冲中的也算已接受）；flush 失败时水位线
        // 回滚到已持久化序号，允许同序号重放（transient failure 语义不变）。
        if (event.sequence() <= bufferedSequence) {
            return;
        }
        if (deadlineNanos - System.nanoTime() <= 0) {
            markIncomplete(event, "execution time budget exhausted");
            return;
        }
        try {
            writeBuffer.add(toStep(event));
            bufferedSequence = event.sequence();
            if (writeBuffer.size() >= writeBatchSize) {
                flushWithinBudget(event);
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            markIncomplete(event, "interrupted while waiting for write permit");
        } catch (Throwable failure) {
            if (failure instanceof ExecutionException executionFailure) {
                rethrowIfFatal(executionFailure.getCause());
            }
            rethrowIfFatal(failure);
            // 批量写失败（含 JDBC 异常包装）：缓冲已清空，回滚水位线允许同序号重放
            writeBuffer.clear();
            bufferedSequence = lastEventSequence;
            markIncomplete(event, failure);
        }
    }

    /**
     * Trace 写入失败不破坏业务执行（降级为 INCOMPLETE），但必须留下一条可诊断的警告：
     * 只记首次原因，避免逐事件刷屏。
     */
    private void markIncomplete(TraceEvent event, String reason) {
        if (!incomplete) {
            LOG.warn("trace persistence degraded to INCOMPLETE execId={} traceId={} seq={} reason={}",
                    execId, traceId, event == null ? lastEventSequence : event.sequence(), reason);
        }
        incomplete = true;
    }

    private void markIncomplete(TraceEvent event, Throwable failure) {
        if (!incomplete) {
            LOG.warn("trace persistence degraded to INCOMPLETE execId={} traceId={} seq={}",
                    execId, traceId, event == null ? lastEventSequence : event.sequence(), failure);
        }
        incomplete = true;
    }

    /**
     * 把当前缓冲批量落库。执行线程同步等待 JDBC 返回（预算内），
     * 许可证在 JDBC 真正返回后释放；失败一律降级 INCOMPLETE，不影响业务执行。
     */
    private void flushWithinBudget(TraceEvent event)
            throws InterruptedException, ExecutionException {
        if (writeBuffer.isEmpty()) {
            return;
        }
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0 || !writePermits.tryAcquire(remaining, TimeUnit.NANOSECONDS)) {
            writeBuffer.clear();
            bufferedSequence = lastEventSequence;
            markIncomplete(event, "write window exhausted before acquire");
            return;
        }
        List<YcExecStep> batch = new ArrayList<>(writeBuffer);
        writeBuffer.clear();
        FutureTask<Integer> write = new FutureTask<>(
                () -> steps.insertBatchBySequenceIfAbsent(batch));
        try {
            Thread.startVirtualThread(() -> {
                try {
                    write.run();
                } finally {
                    writePermits.release();
                }
            });
        } catch (Throwable failure) {
            writePermits.release();
            write.cancel(true);
            bufferedSequence = lastEventSequence;
            throw failure;
        }
        try {
            Integer rows = write.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (rows != null && rows < 0) {
                // 与单行语义一致：负返回值视为未落库，降级 INCOMPLETE 且不推进序号
                markIncomplete(event, "mapper reported negative affected rows");
                return;
            }
            // 批内一次 INSERT 原子生效，成功后才推进已持久化序号（失败重放语义不变）
            lastEventSequence = batch.get(batch.size() - 1).getStepOrder();
            bufferedSequence = lastEventSequence;
        } catch (TimeoutException failure) {
            write.cancel(true);
            bufferedSequence = lastEventSequence;
            markIncomplete(event, "batch write exceeded time budget");
        }
    }

    /** 终态读取前必须先落盘缓冲；幂等，incomplete()/lastEventSequence() 自动调用。 */
    public synchronized void flush() {
        if (writeBuffer.isEmpty()) {
            return;
        }
        try {
            flushWithinBudget(null);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            writeBuffer.clear();
            bufferedSequence = lastEventSequence;
            markIncomplete(null, "interrupted during final flush");
        } catch (Exception failure) {
            writeBuffer.clear();
            bufferedSequence = lastEventSequence;
            markIncomplete(null, failure);
        }
    }

    public synchronized boolean incomplete() {
        flush();
        return incomplete;
    }

    public synchronized long lastEventSequence() {
        flush();
        return lastEventSequence;
    }

    private YcExecStep toStep(TraceEvent event) {
        if (event.sequence() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("trace sequence exceeds database step_order range");
        }
        YcExecStep step = new YcExecStep();
        step.setId(IdUtil.getSnowflakeNextId());
        step.setExecId(execId);
        step.setTraceId(traceId);
        step.setStepOrder((int) event.sequence());
        step.setNodeId(event.nodeId());
        step.setNodeName(event.nodeId());
        Object nodeType = event.details().get("nodeType");
        step.setNodeType(nodeType == null ? null : String.valueOf(nodeType));
        step.setEventType(event.type().name());
        step.setAttempt(event.attempt());
        step.setChainCode(event.chainCode());
        step.setChainVersion(event.chainVersion());
        step.setDetailJson(sanitizer.sanitize(event.details()));
        step.setSuccess(success(event.type(), event.error() != null));
        step.setErrorMsg(event.error() == null ? null
                : sanitizer.sanitizeText(event.error().message(), 900));
        Date timestamp = Date.from(event.timestamp());
        step.setStartTime(timestamp);
        step.setEndTime(timestamp);
        step.setDurationMs(event.durationMs());
        return step;
    }

    private static Integer success(TraceEventType type, boolean hasError) {
        if (hasError || type == TraceEventType.NODE_FAILED) {
            return 0;
        }
        return switch (type) {
            case CHAIN_FINISHED, NODE_SUCCEEDED, ATTEMPT_FINISHED,
                    BRANCH_FINISHED, LOOP_ITERATION_FINISHED,
                    SCRIPT_PROCESS_FINISHED, CONTEXT_PATCH_APPLIED -> 1;
            default -> null;
        };
    }

    @SuppressWarnings("removal")
    private static void rethrowIfFatal(Throwable failure) {
        if (failure instanceof VirtualMachineError
                || failure instanceof ThreadDeath
                || failure instanceof LinkageError) {
            throw (Error) failure;
        }
    }
}
