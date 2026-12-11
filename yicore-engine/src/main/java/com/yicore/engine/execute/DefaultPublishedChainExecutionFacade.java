/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.contract.InputContractValidator;
import com.yicore.engine.contract.OutputContractProjector;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.runtime.registry.RuntimeRegistryCoordinator;
import com.yicore.engine.runtime.registry.RuntimeRegistryLease;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.trace.ExecutionFinalizationCommand;
import com.yicore.engine.trace.ExecutionFinalizationQueue;
import com.yicore.engine.trace.TraceDetailSanitizer;
import com.yicore.engine.trace.TraceSession;
import com.yicore.engine.trace.TraceSinkFailureLogger;
import com.yicore.engine.trace.TraceStatus;
import com.yicore.runtime.trace.TraceSink;
import com.yicore.engine.util.PayloadSanitizeUtil;
import com.yicore.common.web.TraceIdUtil;
import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Executes only the exact published Registry snapshot pinned by one lease. */
@Component
@ConditionalOnProperty(
        prefix = "yicore.runtime",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public final class DefaultPublishedChainExecutionFacade implements PublishedChainExecutionFacade {
    private static final Logger log =
            LoggerFactory.getLogger(DefaultPublishedChainExecutionFacade.class);
    private static final String DEL_NORMAL = "0";
    private static final int ENABLED = 1;
    private static final int PAYLOAD_MAX_BYTES = 65_536;
    private static final int ERROR_MAX_CHARS = 900;

    private final RuntimeRegistryCoordinator coordinator;
    private final ChainRuntime runtime;
    private final YcChainMapper chains;
    private final YcExecLogMapper logs;
    private final DatabaseTraceSink traceSink;
    private final InputContractValidator inputValidator;
    private final OutputContractProjector outputProjector;
    private final TraceDetailSanitizer payloadSanitizer;
    private final ExecutionFinalizationQueue finalizationQueue;
    private com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    @org.springframework.beans.factory.annotation.Autowired
    public void setReleases(com.yicore.engine.runtime.registry.ReleaseDependencies releases) { this.releases = releases; }
    private com.yicore.engine.security.ExecutionAdmission admission;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAdmission(com.yicore.engine.security.ExecutionAdmission admission) { this.admission = admission; }

    public DefaultPublishedChainExecutionFacade(
            RuntimeRegistryCoordinator coordinator,
            ChainRuntime runtime,
            YcChainMapper chains,
            YcExecLogMapper logs,
            DatabaseTraceSink traceSink,
            InputContractValidator inputValidator,
            OutputContractProjector outputProjector,
            ObjectMapper json,
            ExecutionFinalizationQueue finalizationQueue) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.chains = Objects.requireNonNull(chains, "chains");
        this.logs = Objects.requireNonNull(logs, "logs");
        this.traceSink = Objects.requireNonNull(traceSink, "traceSink");
        this.inputValidator = Objects.requireNonNull(inputValidator, "inputValidator");
        this.outputProjector = Objects.requireNonNull(outputProjector, "outputProjector");
        this.payloadSanitizer = new TraceDetailSanitizer(
                Objects.requireNonNull(json, "json"), 8, PAYLOAD_MAX_BYTES);
        this.finalizationQueue = Objects.requireNonNull(finalizationQueue, "finalizationQueue");
    }

    @Override
    public YcExecuteResult execute(
            String chainCode, Map<String, Object> input, YcExecuteOptions options) {
        if (options != null && options.getExecutionPhaseTracker() != null) {
            options.getExecutionPhaseTracker().markNotStarted();
        }
        String code = requireChainCode(chainCode);
        try (var tenantLease = admission.holdTenant(code)) {
            admission.require(code, options);
            requireExecutableMetadata(code);
            String environment = options == null || options.getEnvironmentCode() == null
                    ? "production" : options.getEnvironmentCode();
            var deployed = admission.deployedVersion(code, environment);
            if (options != null && options.getPinnedVersion() != null
                    && (!options.getPinnedVersion().equals(deployed.version())
                    || !options.getPinnedHash().equals(deployed.hash()))) {
                throw new com.yicore.common.exception.BizException(409, "排队期间流程发布版本已变化，本次未执行，请检查后重新提交");
            }

            String previousTraceId = MDC.get(TraceIdUtil.TRACE_ID_KEY);
            String traceId = traceId(options);
            MDC.put(TraceIdUtil.TRACE_ID_KEY, traceId);
            try (ExecutionFinalizationQueue.Reservation reservation = reserveFinalization(traceId);
                 RuntimeRegistryLease lease = coordinator.acquireDeployed(environment, code)) {
                PublishedChainSnapshot snapshot = PublishedChainSnapshot.from(lease);
                if (options != null && options.getPinnedVersion() != null
                        && (!options.getPinnedVersion().equals(snapshot.chainVersion()) || !options.getPinnedHash().equals(snapshot.compiledHash()))) {
                    throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, "执行节点尚未加载受理时的发布快照");
                }
                releases.requireExecutable(snapshot.chain());
                Map<String, Object> normalized = inputValidator.validateAndNormalize(
                        snapshot.chain(), input == null ? Map.of() : input);
                long execId = executionId(options);
                Date startedAt = new Date();
                insertRunning(execId, traceId, snapshot, normalized, options, startedAt);

                TraceSession session = traceSink.open(
                        execId, traceId, snapshot.chain().limits().timeoutMs());
                // runtime 依设计吞掉 sink 异常；在吞掉前记录失败，避免轨迹静默丢失。
                TraceSink observedSink = new TraceSinkFailureLogger(session, execId);
                ExecutionResult execution;
                try {
                    if (options != null && options.getExecutionPhaseTracker() != null) {
                        options.getExecutionPhaseTracker().markStarted();
                    }
                    execution = runtime.execute(
                            snapshot.chain(),
                            normalized,
                            new ExecutionOptions(
                                    traceId,
                                    observedSink,
                                    cancellationSource(options),
                                    Clock.systemUTC(),
                                    null,
                                    null,
                                    environment));
                } catch (RuntimeException failure) {
                    TraceStatus status = session.incomplete()
                            ? TraceStatus.INCOMPLETE : TraceStatus.COMPLETE;
                    finalizeFailure(execId, traceId, startedAt, snapshot, session, status, failure);
                    throw new EnginePlatformException(
                            EngineErrorCode.VALIDATION_FAILED,
                            "Runtime execution failed",
                            failure);
                }
                if (!traceId.equals(execution.executionId())
                        || !snapshot.chainCode().equals(execution.chainCode())
                        || !snapshot.chainVersion().equals(execution.chainVersion())) {
                    EnginePlatformException failure = new EnginePlatformException(
                            EngineErrorCode.VALIDATION_FAILED,
                            "Runtime result identity does not match the published snapshot");
                    finalizeFailure(execId, traceId, startedAt, snapshot, session,
                            TraceStatus.INCOMPLETE, failure);
                    throw failure;
                }

                Map<String, Object> output;
                try {
                    output = outputProjector.project(snapshot.chain(), execution.output());
                } catch (EnginePlatformException failure) {
                    TraceStatus status = session.incomplete()
                            ? TraceStatus.INCOMPLETE : TraceStatus.COMPLETE;
                    finalizeFailure(execId, traceId, startedAt, snapshot, session, status, failure);
                    throw failure;
                }

                boolean success = execution.status() == ExecutionStatus.SUCCEEDED
                        || execution.status() == ExecutionStatus.HALTED && execution.error() == null;
                TraceStatus status = session.incomplete()
                        ? TraceStatus.INCOMPLETE : TraceStatus.COMPLETE;
                YcExecuteResult result = new YcExecuteResult(
                        traceId,
                        execId,
                        execution.status().name(),
                        success,
                        execution.durationMs(),
                        message(execution, success),
                        output,
                        List.of(),
                        snapshot.chainCode(),
                        snapshot.chainVersion(),
                        snapshot.compiledHash(),
                        status.name(),
                        session.lastEventSequence());
                if (options != null && options.getResultCheckpoint() != null) {
                    options.getResultCheckpoint().accept(result);
                }
                boolean finalized = finalizeExecution(execId, execution, output, session, status, snapshot.chain());
                if (!finalized) {
                    return new YcExecuteResult(
                            result.traceId(), result.execId(), result.status(), result.success(),
                            result.durationMs(), result.message(), result.output(), result.steps(),
                            result.chainCode(), result.chainVersion(), result.compiledHash(),
                            TraceStatus.INCOMPLETE.name(), result.lastEventSequence());
                }
                return result;
            } finally {
                if (previousTraceId == null) {
                    TraceIdUtil.clear();
                } else {
                    MDC.put(TraceIdUtil.TRACE_ID_KEY, previousTraceId);
                }
            }
        }

    }

    private ExecutionFinalizationQueue.Reservation reserveFinalization(String traceId) {
        try {
            ExecutionFinalizationQueue.Reservation reservation = finalizationQueue.reserve(traceId);
            if (reservation == null) {
                throw new IllegalStateException("Execution finalization capacity is exhausted");
            }
            return reservation;
        } catch (RuntimeException failure) {
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                    "Unable to reserve execution finalization capacity", failure);
        }
    }

    private YcChain requireExecutableMetadata(String chainCode) {
        YcChain chain = chains.selectOne(new LambdaQueryWrapper<YcChain>()
                .eq(YcChain::getChainName, chainCode)
                .eq(YcChain::getDelFlag, DEL_NORMAL)
                .last("LIMIT 1"));
        if (chain == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND, "Chain does not exist: " + chainCode);
        }
        if (!Integer.valueOf(ENABLED).equals(chain.getEnable())) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "Chain is disabled: " + chainCode);
        }
        if (chain.getPublishedVersionNo() == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "Chain is not published: " + chainCode);
        }
        return chain;
    }

    private void insertRunning(
            long execId,
            String traceId,
            PublishedChainSnapshot snapshot,
            Map<String, Object> input,
            YcExecuteOptions options,
            Date startedAt) {
        YcExecLog record = new YcExecLog();
        record.setId(execId);
        record.setTraceId(traceId);
        record.setRequestId(traceId);
        record.setChainName(snapshot.chainCode());
        record.setTenantId(admission.flowTenant(snapshot.chainCode()));
        record.setChainVersion(snapshot.chainVersion());
        record.setCompiledHash(snapshot.compiledHash());
        record.setTraceStatus("RUNNING");
        record.setLastEventSequence(0L);
        record.setExecuteMode(options == null
                ? "debug" : StringUtils.defaultIfBlank(options.getExecuteMode(), "biz"));
        record.setEnvironmentCode(options == null || options.getEnvironmentCode() == null
                ? "production" : options.getEnvironmentCode());
        record.setRequestJson(safeJson(com.yicore.engine.flow.FlowDiagnosticSchema.redact(snapshot.chain(), input, true)));
        record.setStartTime(startedAt);
        record.setCreateTime(startedAt);
        record.setOperatorId(operatorId());
        record.setOperatorName(operatorName());
        if (options != null && options.getConsumerCode() != null) {
            record.setOperatorId(options.getConsumerCode());
            record.setOperatorName(options.getConsumerCode());
        } else if (options != null && options.getExecutionUserId() != null) {
            record.setOperatorId(options.getExecutionUserId().toString());
            record.setOperatorName("调度用户 " + options.getExecutionUserId());
        }
        applyOptions(record, options);
        try {
            if (logs.insert(record) != 1) {
                throw new IllegalStateException("RUNNING record was not inserted");
            }
        } catch (RuntimeException failure) {
            throw new EnginePlatformException(
                    EngineErrorCode.PERSISTENCE_FAILED,
                    "Unable to persist RUNNING execution record",
                    failure);
        }
    }

    private boolean finalizeExecution(
            long execId,
            ExecutionResult execution,
            Map<String, Object> output,
            TraceSession session,
            TraceStatus traceStatus, com.yicore.runtime.compile.CompiledChain executedChain) {
        Date completedAt = new Date();
        YcExecLog patch = new YcExecLog();
        patch.setId(execId);
        boolean success = execution.status() == ExecutionStatus.SUCCEEDED
                || execution.status() == ExecutionStatus.HALTED && execution.error() == null;
        patch.setSuccess(success ? 1 : 0);
        patch.setEndTime(completedAt);
        patch.setDurationMs(execution.durationMs());
        patch.setTraceStatus(traceStatus.name());
        patch.setLastEventSequence(session.lastEventSequence());
        String responseJson = safeJson(Map.ofEntries(
                Map.entry("status", execution.status().name()),
                Map.entry("output", com.yicore.engine.flow.FlowDiagnosticSchema.redact(executedChain, output, false)),
                Map.entry("executionId", execution.executionId()),
                Map.entry("chainCode", execution.chainCode()),
                Map.entry("chainVersion", execution.chainVersion())));
        patch.setResponseJson(responseJson);
        ExecutionError error = execution.error();
        String errorCode = error == null ? null : error.code();
        if (error != null) {
            patch.setErrorMsg(PayloadSanitizeUtil.sanitizeAndTruncate(
                    error.code() + ": " + error.message(), ERROR_MAX_CHARS));
        }
        ExecutionFinalizationCommand command = new ExecutionFinalizationCommand(
                execution.executionId(), success, errorCode, responseJson,
                session.lastEventSequence(), traceStatus, completedAt.toInstant(), null);
        return persistFinalization(patch, command, execId);
    }

    private void finalizeFailure(
            long execId,
            String traceId,
            Date startedAt,
            PublishedChainSnapshot snapshot,
            TraceSession session,
            TraceStatus traceStatus,
            RuntimeException failure) {
        YcExecLog patch = new YcExecLog();
        Date completedAt = new Date();
        patch.setId(execId);
        patch.setSuccess(0);
        patch.setEndTime(completedAt);
        patch.setDurationMs(Math.max(0L, completedAt.getTime() - startedAt.getTime()));
        patch.setTraceStatus(traceStatus.name());
        patch.setLastEventSequence(session.lastEventSequence());
        String responseJson = safeJson(Map.of(
                "executionId", traceId,
                "chainCode", snapshot.chainCode(),
                "chainVersion", snapshot.chainVersion(),
                "status", "FAILED"));
        patch.setResponseJson(responseJson);
        String errorMessage = PayloadSanitizeUtil.sanitizeAndTruncate(
                StringUtils.defaultIfBlank(failure.getMessage(), "Execution failed"),
                ERROR_MAX_CHARS);
        patch.setErrorMsg(errorMessage);
        String errorCode = failure instanceof EnginePlatformException platformFailure
                ? platformFailure.code().name()
                : EngineErrorCode.VALIDATION_FAILED.name();
        ExecutionFinalizationCommand command = new ExecutionFinalizationCommand(
                traceId, false, errorCode, responseJson, session.lastEventSequence(),
                traceStatus, completedAt.toInstant(), null);
        persistFinalization(patch, command, execId);
    }

    private boolean persistFinalization(
            YcExecLog patch, ExecutionFinalizationCommand command, long execId) {
        try {
            if (logs.updateById(patch) != 1) {
                throw new IllegalStateException("execution finalization did not update one row");
            }
            return true;
        } catch (RuntimeException failure) {
            log.warn("Execution finalization persistence failed traceId={} execId={}: {}",
                    command.traceId(), execId, failure.getMessage(), failure);
            enqueueFinalization(command, execId);
            return false;
        }
    }

    private void enqueueFinalization(ExecutionFinalizationCommand command, long execId) {
        try {
            if (!finalizationQueue.enqueue(command)) {
                throw new IllegalStateException("Execution finalization queue is full");
            }
        } catch (RuntimeException queueFailure) {
            log.warn("Execution finalization enqueue failed traceId={} execId={}: {}",
                    command.traceId(), execId, queueFailure.getMessage(), queueFailure);
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                    "Unable to persist execution finalization", queueFailure);
        }
    }

    private String safeJson(Object value) {
        return payloadSanitizer.sanitize(value);
    }

    private static String requireChainCode(String chainCode) {
        if (chainCode == null || chainCode.isBlank()) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "chainCode must not be blank");
        }
        return chainCode.trim();
    }

    private static long executionId(YcExecuteOptions options) {
        return options != null && options.getPreassignedExecId() != null
                ? options.getPreassignedExecId() : IdUtil.getSnowflakeNextId();
    }

    /** 调用方通过 options 携带已创建的取消句柄时复用之，否则自建（原行为）。 */
    private static CancellationSource cancellationSource(YcExecuteOptions options) {
        return options != null && options.getCancellationSource() != null
                ? options.getCancellationSource() : new CancellationSource();
    }

    private static String traceId(YcExecuteOptions options) {
        if (options != null && StringUtils.isNotBlank(options.getPreassignedTraceId())) {
            return options.getPreassignedTraceId().trim();
        }
        return TraceIdUtil.getOrCreate();
    }

    private static void applyOptions(YcExecLog record, YcExecuteOptions options) {
        if (options == null) {
            record.setAsyncFlag(0);
            record.setCallbackStatus("NONE");
            record.setCallbackAttempts(0);
            return;
        }
        record.setIdempotencyKey(options.getIdempotencyKey());
        record.setAsyncFlag(Boolean.TRUE.equals(options.getAsyncFlag()) ? 1 : 0);
        record.setCallbackStatus(Boolean.TRUE.equals(options.getCallbackRequested())
                ? "PENDING" : "NONE");
        record.setCallbackAttempts(0);
    }

    private static String operatorId() {
        Long userId = SecurityContext.currentUserId();
        return userId == null ? null : Long.toString(userId);
    }

    private static String operatorName() {
        String nickname = SecurityContext.currentNickName();
        return StringUtils.isNotBlank(nickname)
                ? nickname : SecurityContext.currentUsername();
    }

    private static String message(ExecutionResult execution, boolean success) {
        if (success) {
            return execution.status() == ExecutionStatus.HALTED ? "执行已中止" : "执行成功";
        }
        return execution.error() == null
                ? "执行失败" : StringUtils.defaultIfBlank(execution.error().message(), "执行失败");
    }
}
