/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host;

import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ProtocolError;
import com.yicore.script.api.protocol.ReadyMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import com.yicore.script.host.config.WorkerPoolConfig;
import com.yicore.script.host.pool.WorkerPoolManager;
import com.yicore.script.host.source.ResolvedScript;
import com.yicore.script.host.source.ScriptSourceResolver;
import com.yicore.script.host.transport.WorkerClientFactory;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptHostExecutorTest {
    @Test
    void validatesExplicitSourceWithoutResolvingOrExecuting() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();
        AtomicInteger resolverCalls = new AtomicInteger();
        AtomicReference<ValidateMessage> received = new AtomicReference<>();
        ResponsiveLauncher launcher = new ResponsiveLauncher(
                (requestId, executionId) -> ResultMessage.success(
                        requestId, executionId, Map.of()),
                request -> {
                    received.set(request);
                    if (request.script().startsWith("return [")) {
                        return ValidationResultMessage.failure(
                                request.requestId(),
                                new ProtocolError(
                                        "YC-SCRIPT-COMPILE",
                                        "secret compiler detail",
                                        true,
                                        Map.of("stderr", "secret")
                                )
                        );
                    }
                    return ValidationResultMessage.success(request.requestId());
                }
        );
        ScriptSourceResolver resolver = (code, version) -> {
            resolverCalls.incrementAndGet();
            return Optional.empty();
        };
        try (ScriptHostExecutor executor = executor(config, resolver, launcher)) {
            ScriptValidationResult success = executor.validate(new ScriptValidationRequest(
                    "request-1", "groovy", "draft", "3", "1.intdiv(0)"));
            ScriptValidationResult compile = executor.validate(new ScriptValidationRequest(
                    "request-2", "groovy", "draft", "3", "return ["));
            ScriptValidationResult unsupported = executor.validate(new ScriptValidationRequest(
                    "request-3", "ruby", "draft", "3", "return 42"));
            ScriptValidationResult oversized = executor.validate(new ScriptValidationRequest(
                    "request-4", "groovy", "draft", "3", "x".repeat(262_145)));

            assertTrue(success.success());
            assertEquals("return [", received.get().script());
            assertFailureCode(compile, "YC-SCRIPT-COMPILE");
            assertEquals("Script compilation failed", compile.error().message());
            assertFalse(compile.error().retryable());
            assertEquals(Map.of("stage", "compile", "language", "groovy"),
                    compile.error().details());
            assertFailureCode(unsupported, "YC-SCRIPT-PROTOCOL");
            assertFailureCode(oversized, "YC-SCRIPT-PROTOCOL");
            assertEquals(0, resolverCalls.get());
            assertEquals(0, launcher.executionCount());
            assertEquals(2, launcher.validationCount());
        }
    }

    @Test
    void rejectsResolutionAndSizeFailuresBeforeExecutingAWorker() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();
        ResponsiveLauncher launcher = new ResponsiveLauncher(
                (requestId, executionId) -> ResultMessage.success(
                        requestId, executionId, Map.of()));
        ScriptSourceResolver resolver = (code, version) -> switch (code) {
            case "missing" -> Optional.empty();
            case "version-mismatch" -> Optional.of(
                    new ResolvedScript(code, "other", "groovy", "return null"));
            case "language-mismatch" -> Optional.of(
                    new ResolvedScript(code, version, "js", "return null"));
            case "large-script" -> Optional.of(
                    new ResolvedScript(code, version, "groovy", "x".repeat(262_145)));
            default -> Optional.of(new ResolvedScript(code, version, "groovy", "return null"));
        };
        try (ScriptHostExecutor executor = executor(config, resolver, launcher)) {
            assertFailureCode(executor.execute(request("missing", "groovy", Map.of(), 1_024)),
                    "YC-SCRIPT-COMPILE");
            assertFailureCode(executor.execute(request(
                    "version-mismatch", "groovy", Map.of(), 1_024)), "YC-SCRIPT-COMPILE");
            assertFailureCode(executor.execute(request(
                    "language-mismatch", "groovy", Map.of(), 1_024)), "YC-SCRIPT-COMPILE");
            assertFailureCode(executor.execute(request("valid", "ruby", Map.of(), 1_024)),
                    "YC-SCRIPT-PROTOCOL");
            assertFailureCode(executor.execute(request(
                    "large-script", "groovy", Map.of(), 1_024)), "YC-SCRIPT-PROTOCOL");
            assertFailureCode(executor.execute(request(
                    "valid", "groovy", Map.of("value", "x".repeat(1_048_577)), 1_024)),
                    "YC-SCRIPT-PROTOCOL");
            assertEquals(0, launcher.executionCount());
        }
    }

    @Test
    void boundsWorkerOutputByBothCallerBudgetAndHostLimit() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();
        ResponsiveLauncher launcher = new ResponsiveLauncher((requestId, executionId) ->
                ResultMessage.success(requestId, executionId, Map.of("ok", true)));
        ScriptSourceResolver resolver = (code, version) -> Optional.of(
                new ResolvedScript(code, version, "groovy", "return [ok: true]"));
        try (ScriptHostExecutor executor = executor(config, resolver, launcher)) {
            for (long budget : new long[]{1_024, 2_097_152}) {
                assertTrue(executor.execute(request("valid", "groovy", Map.of(), budget)).success());
                assertEquals(Math.min(budget, config.maxOutputBytes()), launcher.lastExecution.get().maxOutputBytes());
            }
        }
    }

    @Test
    void executesResolvedSourceAndSanitizesWorkerFailure() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        ResponsiveLauncher launcher = new ResponsiveLauncher((requestId, executionId) -> {
            if (calls.incrementAndGet() == 1) {
                return ResultMessage.success(requestId, executionId, Map.of("ok", true));
            }
            return ResultMessage.failure(
                    requestId,
                    executionId,
                    new ProtocolError(
                            "YC-SCRIPT-RUNTIME",
                            "secret",
                            true,
                            Map.of("stderr", "secret")
                    )
            );
        });
        ScriptSourceResolver resolver = (code, version) -> Optional.of(
                new ResolvedScript(code, version, "groovy", "return [ok: true]"));
        try (ScriptHostExecutor executor = executor(config, resolver, launcher)) {
            ScriptExecutionResult success = executor.execute(RuntimeProtocolMapperTest.request());
            ScriptExecutionResult failure = executor.execute(RuntimeProtocolMapperTest.request());

            assertTrue(success.success());
            assertEquals(Map.of("ok", true), success.output());
            assertFailureCode(failure, "YC-SCRIPT-RUNTIME");
            assertEquals("Script execution failed", failure.error().message());
            assertFalse(failure.error().retryable());
            assertEquals(Map.of("stage", "runtime", "language", "groovy"),
                    failure.error().details());
            assertEquals(2, launcher.executionCount());
        }
    }

    @Test
    void rejectsRequestsAfterClose() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();
        ResponsiveLauncher launcher = new ResponsiveLauncher(
                (requestId, executionId) -> ResultMessage.success(
                        requestId, executionId, Map.of()));
        ScriptSourceResolver resolver = (code, version) -> Optional.of(
                new ResolvedScript(code, version, "groovy", "return null"));
        ScriptHostExecutor executor = executor(config, resolver, launcher);

        executor.close();

        assertThrows(IllegalStateException.class,
                () -> executor.execute(RuntimeProtocolMapperTest.request()));
    }

    @Test
    void reportsWorkerPoolReadinessAcrossClose() {
        WorkerPoolConfig config = WorkerPoolConfig.defaults();
        ResponsiveLauncher launcher = new ResponsiveLauncher(
                (requestId, executionId) -> ResultMessage.success(
                        requestId, executionId, Map.of()));
        ScriptHostExecutor executor = executor(config, (code, version) -> Optional.empty(), launcher);

        assertTrue(executor.isReady());
        executor.close();
        assertFalse(executor.isReady());
    }

    private static ScriptHostExecutor executor(
            WorkerPoolConfig config,
            ScriptSourceResolver resolver,
            ResponsiveLauncher launcher
    ) {
        WorkerClientFactory factory = new WorkerClientFactory(launcher, config);
        return new ScriptHostExecutor(
                config,
                resolver,
                new WorkerPoolManager(config, factory)
        );
    }

    private static ScriptExecutionRequest request(
            String scriptCode,
            String language,
            Map<String, Object> input,
            long maxOutputBytes
    ) {
        return new ScriptExecutionRequest(
                "request-" + scriptCode,
                "execution-1",
                "node-1",
                language,
                scriptCode,
                "1",
                input,
                1_000,
                maxOutputBytes
        );
    }

    private static void assertFailureCode(ScriptExecutionResult result, String code) {
        assertFalse(result.success());
        assertEquals(code, result.error().code());
    }

    private static void assertFailureCode(ScriptValidationResult result, String code) {
        assertFalse(result.success());
        assertEquals(code, result.error().code());
    }
}

@FunctionalInterface
interface ResultFactory {
    ResultMessage create(String requestId, String executionId);
}

@FunctionalInterface
interface ValidationResultFactory {
    ValidationResultMessage create(ValidateMessage request);
}

final class ResponsiveLauncher implements WorkerLauncher {
    final AtomicReference<ExecuteMessage> lastExecution = new AtomicReference<>();
    private final ResultFactory results;
    private final ValidationResultFactory validations;
    private final AtomicInteger launches = new AtomicInteger();
    private final AtomicInteger executions = new AtomicInteger();
    private final AtomicInteger validationCount = new AtomicInteger();

    ResponsiveLauncher(ResultFactory results) {
        this(results, request -> ValidationResultMessage.success(request.requestId()));
    }

    ResponsiveLauncher(ResultFactory results, ValidationResultFactory validations) {
        this.results = results;
        this.validations = validations;
    }

    @Override
    public WorkerProcess launch(WorkerLaunchSpec spec) {
        try {
            ResponsiveWorkerProcess process = new ResponsiveWorkerProcess(
                    40_000L + launches.incrementAndGet(),
                    spec,
                    request -> {
                        lastExecution.set(request);
                        executions.incrementAndGet();
                        return results.create(request.requestId(), request.executionId());
                    },
                    request -> {
                        validationCount.incrementAndGet();
                        return validations.create(request);
                    }
            );
            return process;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    int executionCount() {
        return executions.get();
    }

    int launchCount() {
        return launches.get();
    }

    int validationCount() {
        return validationCount.get();
    }
}

final class ResponsiveWorkerProcess implements WorkerProcess {
    private final long pid;
    private final PipedInputStream hostStdout = new PipedInputStream();
    private final PipedOutputStream workerStdout;
    private final PipedInputStream workerStdin = new PipedInputStream();
    private final PipedOutputStream hostStdin;
    private final AtomicBoolean alive = new AtomicBoolean(true);
    private final Thread worker;

    ResponsiveWorkerProcess(
            long pid,
            WorkerLaunchSpec spec,
            Function<ExecuteMessage, ResultMessage> resultFactory,
            Function<ValidateMessage, ValidationResultMessage> validationResultFactory
    ) throws IOException {
        this.pid = pid;
        this.workerStdout = new PipedOutputStream(hostStdout);
        this.hostStdin = new PipedOutputStream(workerStdin);
        ProtocolCodec codec = new ProtocolCodec();
        writeLine(codec.writeReady(new ReadyMessage(
                ScriptProtocol.READY,
                ScriptProtocol.VERSION,
                spec.language(),
                spec.workerId()
        )));
        this.worker = Thread.ofPlatform()
                .daemon(true)
                .name("responsive-worker-" + pid)
                .start(() -> run(codec, resultFactory, validationResultFactory));
    }

    @Override
    public InputStream stdout() {
        return hostStdout;
    }

    @Override
    public OutputStream stdin() {
        return hostStdin;
    }

    @Override
    public InputStream stderr() {
        return InputStream.nullInputStream();
    }

    @Override
    public long pid() {
        return pid;
    }

    @Override
    public boolean isAlive() {
        return alive.get();
    }

    @Override
    public boolean waitFor(Duration timeout) throws InterruptedException {
        worker.join(timeout.toMillis());
        return !alive.get();
    }

    @Override
    public void destroy() {
        close();
    }

    @Override
    public void destroyForcibly() {
        close();
    }

    @Override
    public void close() {
        if (!alive.compareAndSet(true, false)) {
            return;
        }
        try {
            hostStdin.close();
        } catch (IOException ignored) {
            // Test process shutdown is best effort.
        }
        try {
            workerStdout.close();
        } catch (IOException ignored) {
            // Test process shutdown is best effort.
        }
    }

    private void run(
            ProtocolCodec codec,
            Function<ExecuteMessage, ResultMessage> resultFactory,
            Function<ValidateMessage, ValidationResultMessage> validationResultFactory
    ) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(workerStdin, StandardCharsets.UTF_8))) {
            String line;
            while (alive.get() && (line = reader.readLine()) != null) {
                Object request = codec.read(line);
                if (request instanceof ExecuteMessage execute) {
                    writeLine(codec.writeResult(resultFactory.apply(execute)));
                } else if (request instanceof ValidateMessage validate) {
                    writeLine(codec.writeValidationResult(validationResultFactory.apply(validate)));
                } else {
                    throw new IllegalStateException("Unexpected request type");
                }
            }
        } catch (Exception ignored) {
            // Test process exits when the Host closes its protocol streams.
        } finally {
            alive.set(false);
        }
    }

    private synchronized void writeLine(String line) throws IOException {
        workerStdout.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        workerStdout.flush();
    }
}
