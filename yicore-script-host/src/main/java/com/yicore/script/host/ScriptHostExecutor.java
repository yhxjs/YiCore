/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptExecutorPort;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.pool.WorkerLease;
import com.yicore.script.host.pool.WorkerPoolManager;
import com.yicore.script.host.pool.WorkerPoolStats;
import com.yicore.script.host.source.ResolvedScript;
import com.yicore.script.host.source.ScriptSourceResolver;
import com.yicore.script.host.transport.ScriptHostFailure;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ScriptHostExecutor implements ScriptExecutorPort, AutoCloseable {
    private final WorkerPoolConfig config;
    private final ScriptSourceResolver resolver;
    private final WorkerPoolManager pools;
    private final RuntimeProtocolMapper mapper;
    private final ObjectMapper json;
    private final AtomicBoolean closed = new AtomicBoolean();

    ScriptHostExecutor(
            WorkerPoolConfig config,
            ScriptSourceResolver resolver,
            WorkerPoolManager pools
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.pools = Objects.requireNonNull(pools, "pools");
        this.mapper = new RuntimeProtocolMapper();
        this.json = JsonMapper.builder().build();
    }

    @Override
    public ScriptExecutionResult execute(ScriptExecutionRequest request) {
        Objects.requireNonNull(request, "request");
        requireOpen();
        String language = request.language();
        if (!supported(language)) {
            return mapper.failure(ScriptProtocolErrorCodes.PROTOCOL, language);
        }

        Optional<ResolvedScript> found = resolver.find(request.scriptCode(), request.version());
        if (found == null || found.isEmpty() || !matches(request, found.get())) {
            return mapper.failure(ScriptProtocolErrorCodes.COMPILE, language);
        }
        ResolvedScript resolved = found.get();
        if (exceedsUtf8(resolved.script(), config.maxScriptBytes())
                || exceedsInput(request)) {
            return mapper.failure(ScriptProtocolErrorCodes.PROTOCOL, language);
        }
        if (request.timeoutMs() > config.maxExecutionTimeoutMs()) {
            // worker 端无自保超时，100% 依赖 host kill；无上限的 timeoutMs 会让
            // 硬超时机制形同虚设，因此在 host 入口封顶。
            return mapper.failure(ScriptProtocolErrorCodes.PROTOCOL, language);
        }

        // The caller supplies its remaining context budget; the worker also enforces its own smaller output limit.
        var bounded = new ScriptExecutionRequest(request.requestId(), request.executionId(), request.nodeId(),
                request.language(), request.scriptCode(), request.version(), request.input(), request.timeoutMs(),
                Math.min(request.maxOutputBytes(), config.maxOutputBytes()));
        ExecuteMessage wire = mapper.toExecute(bounded, resolved.script());
        try (WorkerLease lease = pools.acquire(language)) {
            ResultMessage result = lease.client().execute(
                    wire,
                    Duration.ofMillis(request.timeoutMs())
            );
            return mapper.toRuntime(result, language);
        } catch (CancellationException failure) {
            throw failure;
        } catch (ScriptHostFailure failure) {
            return mapper.toRuntime(failure, language);
        }
    }

    public ScriptValidationResult validate(ScriptValidationRequest request) {
        Objects.requireNonNull(request, "request");
        requireOpen();
        String language = request.language();
        if (!supported(language)
                || exceedsUtf8(request.source(), config.maxScriptBytes())) {
            return mapper.validationFailure(ScriptProtocolErrorCodes.PROTOCOL, language);
        }

        ValidateMessage wire = mapper.toValidate(request);
        try (WorkerLease lease = pools.acquire(language)) {
            ValidationResultMessage result = lease.client().validate(
                    wire,
                    Duration.ofMillis(config.workerStartupTimeoutMs())
            );
            return mapper.toRuntime(result, language);
        } catch (CancellationException failure) {
            throw failure;
        } catch (ScriptHostFailure failure) {
            return mapper.toValidation(failure, language);
        }
    }

    /** Whether both language pools can currently accept execution work. */
    public boolean isReady() {
        return !closed.get() && pools.isReady();
    }

    public WorkerPoolStats workerPoolStats(String language) {
        return closed.get() ? WorkerPoolStats.EMPTY : pools.stats(language);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            pools.close();
        }
    }

    private boolean exceedsInput(ScriptExecutionRequest request) {
        try {
            return json.writeValueAsBytes(request.input()).length > config.maxInputBytes();
        } catch (JsonProcessingException failure) {
            return true;
        }
    }

    private static boolean matches(ScriptExecutionRequest request, ResolvedScript resolved) {
        return request.scriptCode().equals(resolved.scriptCode())
                && request.version().equals(resolved.version())
                && request.language().equals(resolved.language());
    }

    private static boolean exceedsUtf8(String value, long limit) {
        return value.getBytes(StandardCharsets.UTF_8).length > limit;
    }

    private static boolean supported(String language) {
        return "groovy".equals(language) || "js".equals(language);
    }

    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException("Script host executor is closed");
        }
    }
}
