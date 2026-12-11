/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.api.protocol.BoundedLineReader;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ProtocolException;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class WorkerClient implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerClient.class);
    private final WorkerProcessReaper.ManagedProcess managedProcess;
    private final WorkerProcess process;
    private final String language;
    private final ProtocolCodec codec;
    private final BoundedLineReader protocolReader;
    private final StderrDrainer stderrDrainer;
    private final ExecutorService ioExecutor;
    private final ExecutorService terminationExecutor;
    private final ScheduledExecutorService scheduler;
    private final WorkerProcessReaper processReaper;
    private final long workerKillWaitMs;
    private final AtomicReference<WorkerState> state =
            new AtomicReference<>(WorkerState.STARTING);
    private final AtomicBoolean killStarted = new AtomicBoolean();
    private final CompletableFuture<Void> killCompleted = new CompletableFuture<>();
    private final Object requestLock = new Object();
    private RequestContext activeRequest;

    WorkerClient(
            WorkerProcessReaper.ManagedProcess managedProcess,
            String language,
            ProtocolCodec codec,
            BoundedLineReader protocolReader,
            StderrDrainer stderrDrainer,
            ExecutorService ioExecutor,
            ExecutorService terminationExecutor,
            ScheduledExecutorService scheduler,
            WorkerProcessReaper processReaper,
            long workerKillWaitMs
    ) {
        this.managedProcess = Objects.requireNonNull(managedProcess, "managedProcess");
        this.process = managedProcess.process();
        this.language = Objects.requireNonNull(language, "language");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.protocolReader = Objects.requireNonNull(protocolReader, "protocolReader");
        this.stderrDrainer = Objects.requireNonNull(stderrDrainer, "stderrDrainer");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.terminationExecutor = Objects.requireNonNull(terminationExecutor, "terminationExecutor");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.processReaper = Objects.requireNonNull(processReaper, "processReaper");
        if (workerKillWaitMs <= 0) {
            throw new IllegalArgumentException("workerKillWaitMs must be greater than zero");
        }
        this.workerKillWaitMs = workerKillWaitMs;
    }

    void markReady() {
        if (!state.compareAndSet(WorkerState.STARTING, WorkerState.IDLE)) {
            throw new IllegalStateException("Worker is not starting");
        }
        ioExecutor.submit(this::readLoop);
    }

    public ResultMessage execute(ExecuteMessage request, Duration timeout) {
        return exchange(request, timeout, ResultMessage.class);
    }

    public ValidationResultMessage validate(ValidateMessage request, Duration timeout) {
        try {
            return exchange(request, timeout, ValidationResultMessage.class);
        } catch (ScriptHostFailure failure) {
            if (ScriptProtocolErrorCodes.TIMEOUT.equals(failure.code())
                    || ScriptProtocolErrorCodes.WORKER_EXIT.equals(failure.code())) {
                throw ScriptHostFailure.protocol(failure);
            }
            throw failure;
        }
    }

    private <T> T exchange(Object request, Duration timeout, Class<T> responseType) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be greater than zero");
        }
        AtomicReference<Terminal> terminal = new AtomicReference<>();
        CompletableFuture<Object> completion = new CompletableFuture<>();
        RequestContext context = new RequestContext(request, terminal, completion);
        synchronized (requestLock) {
            if (!state.compareAndSet(WorkerState.IDLE, WorkerState.BUSY)
                    || activeRequest != null) {
                throw new IllegalStateException("Worker is not idle");
            }
            activeRequest = context;
        }
        ScheduledFuture<?> timeoutTask = null;
        try {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("caller already interrupted");
            }
            if (!language.equals(requestLanguage(request))) {
                finishFailure(
                        Terminal.PROTOCOL,
                        ScriptHostFailure.protocol(
                                new ProtocolException("Request language does not match worker")),
                        context
                );
            } else {
                stderrDrainer.reset();
                // 必须先武装超时再写请求：请求体可达 1MB+，远超 OS pipe 缓冲，
                // 若 worker 假死（停止消费 stdin），write 会永久阻塞——
                // 唯一能解除阻塞的是超时任务触发 kill/关流，因此它必须先行调度。
                timeoutTask = scheduler.schedule(
                        () -> finishTimeout(context),
                        timeout.toNanos(),
                        TimeUnit.NANOSECONDS
                );
                write(request);
            }
            return responseType.cast(await(completion));
        } catch (InterruptedException failure) {
            if (timeoutTask != null) {
                timeoutTask.cancel(false);
            }
            clearActive(context);
            killAndWait();
            Thread.currentThread().interrupt();
            throw new CancellationException("Script execution interrupted");
        } catch (ProtocolException failure) {
            finishFailure(
                    Terminal.PROTOCOL,
                    ScriptHostFailure.protocol(failure),
                    context
            );
            return responseType.cast(awaitUninterruptibly(completion));
        } catch (IOException failure) {
            finishFailure(
                    Terminal.WORKER_EXIT,
                    ScriptHostFailure.workerExit(failure),
                    context
            );
            return responseType.cast(awaitUninterruptibly(completion));
        } finally {
            if (timeoutTask != null) {
                timeoutTask.cancel(false);
            }
        }
    }

    public WorkerState state() {
        return state.get();
    }

    public boolean reusable() {
        return state.get() == WorkerState.IDLE && process.isAlive();
    }

    /** 已完成启动且进程存活；执行中的 Worker 仍提供健康能力。 */
    public boolean healthy() {
        WorkerState current = state.get();
        return (current == WorkerState.IDLE || current == WorkerState.BUSY)
                && process.isAlive();
    }

    public long pid() {
        return process.pid();
    }

    @Override
    public void close() {
        killAndWait();
    }

    private void write(Object request) throws IOException {
        byte[] line = (codec.write(request) + "\n").getBytes(StandardCharsets.UTF_8);
        OutputStream output = process.stdin();
        output.write(line);
        output.flush();
    }

    private void readLoop() {
        try {
            while (!killStarted.get()) {
                String line = protocolReader.readLine();
                RequestContext context = currentRequest();
                if (line == null) {
                    finishReadFailure(
                            Terminal.WORKER_EXIT,
                            ScriptHostFailure.workerExit(null),
                            context
                    );
                    return;
                }
                if (context == null) {
                    finishIdleProtocolFailure();
                    return;
                }
                Object response = codec.read(line);
                validateResponse(context.request(), response);
                if (process.stdout().available() > 0) {
                    protocolReader.readLine();
                    throw new ProtocolException("Worker emitted more than one protocol message");
                }
                finishResult(response, context);
            }
        } catch (ProtocolException failure) {
            finishReadFailure(
                    Terminal.PROTOCOL,
                    ScriptHostFailure.protocol(failure),
                    currentRequest()
            );
        } catch (IOException failure) {
            ScriptHostFailure hostFailure = process.isAlive()
                    ? ScriptHostFailure.protocol(failure)
                    : ScriptHostFailure.workerExit(failure);
            finishReadFailure(
                    process.isAlive() ? Terminal.PROTOCOL : Terminal.WORKER_EXIT,
                    hostFailure,
                    currentRequest()
            );
        } catch (RuntimeException failure) {
            finishReadFailure(
                    Terminal.PROTOCOL,
                    ScriptHostFailure.protocol(failure),
                    currentRequest()
            );
        }
    }

    private void finishResult(
            Object result,
            RequestContext context
    ) {
        if (!context.terminal().compareAndSet(null, Terminal.RESULT)) {
            return;
        }
        synchronized (requestLock) {
            if (activeRequest == context) {
                activeRequest = null;
                if (process.isAlive()) {
                    state.compareAndSet(WorkerState.BUSY, WorkerState.IDLE);
                } else {
                    state.set(WorkerState.DEAD);
                }
            }
        }
        context.completion().complete(result);
    }

    private void finishFailure(
            Terminal value,
            ScriptHostFailure failure,
            RequestContext context
    ) {
        if (!context.terminal().compareAndSet(null, value)) {
            return;
        }
        logStderrDiagnostics(value, failure);
        clearActive(context);
        killAndWait();
        context.completion().completeExceptionally(failure);
    }

    /**
     * 超时路径专用：killAndWait 最长阻塞 workerKillWaitMs，若直接跑在共享的
     * 单线程 scheduler 上，多个 worker 同时僵死时后续超时会按 5s/个 串行延迟。
     * 这里只抢占终态并清理上下文，真正的 kill 交给独立的有界终止执行器。
     * 终止任务不能与永久阻塞的管道读取共用线程，否则满载时无法释放读取资源。
     */
    private void finishTimeout(RequestContext context) {
        if (!context.terminal().compareAndSet(null, Terminal.TIMEOUT)) {
            return;
        }
        logStderrDiagnostics(Terminal.TIMEOUT, ScriptHostFailure.timeout());
        clearActive(context);
        ScriptHostFailure failure = ScriptHostFailure.timeout();
        try {
            terminationExecutor.execute(() -> {
                try {
                    killAndWait();
                } finally {
                    context.completion().completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException shutdown) {
            killAndWait();
            context.completion().completeExceptionally(failure);
        }
    }

    private void finishReadFailure(
            Terminal value,
            ScriptHostFailure failure,
            RequestContext context
    ) {
        if (context == null) {
            killAndWait();
            return;
        }
        finishFailure(value, failure, context);
    }

    /**
     * 脚本可向 stderr 打印任意业务数据，普通日志仅记录诊断元数据。
     * 有界截断不能替代脱敏，不把诊断原文传给日志实现。
     */
    private void logStderrDiagnostics(Terminal terminal, ScriptHostFailure failure) {
        byte[] snapshot = stderrDrainer.snapshot();
        if (snapshot == null || snapshot.length == 0) {
            return;
        }
        LOG.warn("Worker stderr diagnostics: terminal={} code={} capturedBytes={} truncated={}",
                terminal,
                failure.code(),
                snapshot.length,
                stderrDrainer.truncated());
    }

    private void finishIdleProtocolFailure() {
        state.set(WorkerState.DEAD);
        killAndWait();
    }

    private RequestContext currentRequest() {
        synchronized (requestLock) {
            return activeRequest;
        }
    }

    private void clearActive(RequestContext context) {
        synchronized (requestLock) {
            if (activeRequest == context) {
                activeRequest = null;
            }
        }
    }

    private Object await(CompletableFuture<Object> completion)
            throws InterruptedException {
        try {
            return completion.get();
        } catch (ExecutionException failure) {
            throw propagate(failure.getCause());
        }
    }

    private Object awaitUninterruptibly(CompletableFuture<Object> completion) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return completion.get();
                } catch (InterruptedException failure) {
                    interrupted = true;
                } catch (ExecutionException failure) {
                    throw propagate(failure.getCause());
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void killAndWait() {
        state.set(WorkerState.DEAD);
        if (killStarted.compareAndSet(false, true)) {
            try {
                processReaper.terminate(
                        managedProcess,
                        Duration.ofMillis(workerKillWaitMs)
                );
            } finally {
                killCompleted.complete(null);
            }
        } else {
            boolean interrupted = false;
            while (true) {
                try {
                    killCompleted.get();
                    break;
                } catch (InterruptedException failure) {
                    interrupted = true;
                } catch (ExecutionException impossible) {
                    break;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static RuntimeException propagate(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            return runtime;
        }
        return new IllegalStateException("Unexpected worker completion failure", failure);
    }

    private static String requestLanguage(Object request) {
        if (request instanceof ExecuteMessage execute) {
            return execute.language();
        }
        if (request instanceof ValidateMessage validate) {
            return validate.language();
        }
        throw new IllegalArgumentException("unsupported request type");
    }

    private static void validateResponse(Object request, Object response)
            throws ProtocolException {
        if (request instanceof ExecuteMessage execute) {
            if (!(response instanceof ResultMessage result)) {
                throw new ProtocolException("Expected RESULT response for EXECUTE");
            }
            if (!execute.requestId().equals(result.requestId())
                    || !execute.executionId().equals(result.executionId())) {
                throw new ProtocolException(
                        "RESULT correlation identifiers do not match EXECUTE");
            }
            return;
        }
        if (request instanceof ValidateMessage validate) {
            if (!(response instanceof ValidationResultMessage result)) {
                throw new ProtocolException("Expected VALIDATION_RESULT response for VALIDATE");
            }
            if (!validate.requestId().equals(result.requestId())) {
                throw new ProtocolException(
                        "VALIDATION_RESULT requestId does not match VALIDATE");
            }
            return;
        }
        throw new ProtocolException("Unsupported request type");
    }

    private enum Terminal {
        RESULT,
        TIMEOUT,
        WORKER_EXIT,
        PROTOCOL
    }

    private record RequestContext(
            Object request,
            AtomicReference<Terminal> terminal,
            CompletableFuture<Object> completion
    ) {}
}
