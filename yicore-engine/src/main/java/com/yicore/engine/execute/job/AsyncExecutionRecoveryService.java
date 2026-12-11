/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcExecLogMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Objects;

/** Resolves a durable job against an execution log left by an earlier worker. */
@Service
public final class AsyncExecutionRecoveryService {
    private static final String INDETERMINATE_MESSAGE =
            "existing execution outcome requires manual reconciliation";

    private final YcExecLogMapper logs;

    public AsyncExecutionRecoveryService(YcExecLogMapper logs) {
        this.logs = Objects.requireNonNull(logs, "logs");
    }

    public Recovery recover(Long execId, String traceId) {
        Objects.requireNonNull(execId, "execId");
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId must not be blank");
        }
        YcExecLog existing;
        try {
            existing = logs.selectByExecutionIdentity(execId, traceId);
        } catch (RuntimeException failure) {
            throw persistenceFailure("Unable to inspect an existing execution record", failure);
        }
        if (existing == null) {
            return Recovery.none();
        }
        if (!Objects.equals(execId, existing.getId())
                || !traceId.equals(existing.getTraceId())) {
            markUnknown(existing);
            return Recovery.indeterminate("execution identity conflicts with an existing log");
        }
        if (existing.getSuccess() == null) {
            markUnknown(existing);
            return Recovery.indeterminate(INDETERMINATE_MESSAGE);
        }
        // 观察日志允许脱敏、深度裁剪和截断，不能重建完整业务结果。
        // 完整结果由 Processor 从加密检查点恢复；缺失时不能推断成功或重执行。
        return Recovery.indeterminate("complete encrypted execution result is missing");
    }

    private void markUnknown(YcExecLog existing) {
        if (existing.getId() == null) {
            return;
        }
        try {
            logs.markUnknownIfUnfinished(existing.getId());
        } catch (RuntimeException failure) {
            throw persistenceFailure("Unable to mark an existing execution as UNKNOWN", failure);
        }
    }

    private static EnginePlatformException persistenceFailure(
            String message, RuntimeException failure) {
        return new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, message, failure);
    }

    public enum RecoveryState {
        NONE,
        INDETERMINATE
    }

    public record Recovery(
            RecoveryState state,
            String message) {

        public static Recovery none() {
            return new Recovery(RecoveryState.NONE, null);
        }

        public static Recovery indeterminate(String message) {
            return new Recovery(
                    RecoveryState.INDETERMINATE,
                    StringUtils.defaultIfBlank(message, INDETERMINATE_MESSAGE));
        }
    }
}
