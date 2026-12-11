/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ProtocolError;
import com.yicore.script.api.protocol.ReadyMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerRuntimeTest {
    private final ProtocolCodec codec = new ProtocolCodec();

    @Test
    void writesOneReadyThenProcessesExecuteMessagesSerially() throws Exception {
        List<String> calls = new ArrayList<>();
        ExecutionStub fake = (script, input) -> {
            calls.add(script);
            return Map.of("script", script, "input", input);
        };
        ExecuteMessage first = execute("request-1", "execution-1", "first", Map.of("value", 1), 4096);
        ExecuteMessage second = execute("request-2", "execution-2", "second", Map.of("value", 2), 4096);

        RunResult run = run(fake, lines(codec.writeExecute(first), codec.writeExecute(second)));

        assertEquals(0, run.exitCode());
        assertEquals(List.of("first", "second"), calls);
        assertEquals(3, run.protocolLines().size());
        assertEquals(new ReadyMessage(ScriptProtocol.READY, ScriptProtocol.VERSION, "groovy", "worker-1"),
                codec.readReady(run.protocolLines().get(0)));
        ResultMessage firstResult = codec.readResult(run.protocolLines().get(1));
        assertSuccess(firstResult, "request-1", "execution-1",
                Map.of("script", "first", "input", Map.of("value", 1)));
        ResultMessage secondResult = codec.readResult(run.protocolLines().get(2));
        assertSuccess(secondResult, "request-2", "execution-2",
                Map.of("script", "second", "input", Map.of("value", 2)));
    }

    @Test
    void processesValidateAndExecuteSeriallyWithoutExecutingValidationSource() throws Exception {
        List<String> calls = new ArrayList<>();
        LanguageExecutor fake = new LanguageExecutor() {
            @Override
            public Object execute(String script, Map<String, Object> input) {
                calls.add("execute:" + script);
                return Map.of("ok", true);
            }

            @Override
            public void validate(String script) {
                calls.add("validate:" + script);
            }
        };
        ValidateMessage validate = validate("validate-1", "must-not-run");
        ExecuteMessage execute = execute(
                "request-1", "execution-1", "run", Map.of(), 4096);

        RunResult run = run(fake, lines(codec.writeValidate(validate), codec.writeExecute(execute)));

        assertEquals(0, run.exitCode());
        assertEquals(List.of("validate:must-not-run", "execute:run"), calls);
        assertEquals(3, run.protocolLines().size());
        ValidationResultMessage validation = codec.readValidationResult(run.protocolLines().get(1));
        assertTrue(validation.success());
        assertNull(validation.error());
        assertTrue(codec.readResult(run.protocolLines().get(2)).success());
    }

    @Test
    void validationFailureIsSanitizedAsCompileAndWorkerContinues() throws Exception {
        AtomicInteger validations = new AtomicInteger();
        LanguageExecutor fake = new LanguageExecutor() {
            @Override
            public Object execute(String script, Map<String, Object> input) {
                return Map.of();
            }

            @Override
            public void validate(String script) {
                if (validations.getAndIncrement() == 0) {
                    throw new IllegalStateException("secret validation detail");
                }
            }
        };

        RunResult run = run(fake, lines(
                codec.writeValidate(validate("validate-1", "secret-source")),
                codec.writeValidate(validate("validate-2", "safe-source"))
        ));

        assertEquals(0, run.exitCode());
        ValidationResultMessage failed = codec.readValidationResult(run.protocolLines().get(1));
        assertFalse(failed.success());
        assertEquals(ScriptProtocolErrorCodes.COMPILE, failed.error().code());
        assertEquals("Script compilation failed", failed.error().message());
        assertEquals(Map.of("stage", "compile", "language", "groovy"), failed.error().details());
        assertTrue(codec.readValidationResult(run.protocolLines().get(2)).success());
        assertFalse(run.protocolOutput().contains("secret validation detail"));
        assertFalse(run.protocolOutput().contains("secret-source"));
    }

    @Test
    void validationLanguageMismatchIsFatalWithoutCallingExecutorOrForgingResult() throws Exception {
        AtomicInteger validations = new AtomicInteger();
        LanguageExecutor fake = new LanguageExecutor() {
            @Override
            public Object execute(String script, Map<String, Object> input) {
                return Map.of();
            }

            @Override
            public void validate(String script) {
                validations.incrementAndGet();
            }
        };
        ValidateMessage javascript = new ValidateMessage(
                ScriptProtocol.VALIDATE, ScriptProtocol.VERSION, "validate-1",
                "js", "code-1", "1", "source");

        RunResult run = run(fake, lines(codec.writeValidate(javascript)));

        assertEquals(1, run.exitCode());
        assertEquals(0, validations.get());
        assertEquals(1, run.protocolLines().size());
    }

    @Test
    void exitsNormallyAfterReadyWhenInputIsAtEof() throws Exception {
        AtomicInteger executions = new AtomicInteger();

        RunResult run = run((script, input) -> executions.incrementAndGet(), "");

        assertEquals(0, run.exitCode());
        assertEquals(0, executions.get());
        assertEquals(1, run.protocolLines().size());
        assertEquals("READY", codec.readReady(run.protocolLines().get(0)).type());
    }

    @Test
    void oversizedReadyIsFatalWithoutWritingAnyProtocolBytes() throws Exception {
        int maxProtocolLineBytes = 2 * 1024 * 1024;
        String workerId = "w".repeat(maxProtocolLineBytes);
        String encodedReady = codec.writeReady(new ReadyMessage(
                ScriptProtocol.READY,
                ScriptProtocol.VERSION,
                "groovy",
                workerId
        ));
        assertTrue(encodedReady.getBytes(StandardCharsets.UTF_8).length > maxProtocolLineBytes);
        ByteArrayOutputStream protocol = new ByteArrayOutputStream();
        WorkerRuntime runtime = new WorkerRuntime(
                "groovy",
                workerId,
                (ExecutionStub) (script, input) -> Map.of(),
                codec,
                new BoundedDiagnosticOutputStream(new ByteArrayOutputStream(), 1024)
        );

        int exitCode = runtime.run(new ByteArrayInputStream(new byte[0]), protocol);

        assertEquals(1, exitCode);
        assertEquals(0, protocol.size());
    }

    @Test
    void oversizedFailureResultIsFatalWithoutWritingAnyResultBytes() throws Exception {
        int maxProtocolLineBytes = 2 * 1024 * 1024;
        ExecuteMessage smallest = execute("r", "execution-1", "script", Map.of(), 4096);
        int smallestBytes = codec.writeExecute(smallest).getBytes(StandardCharsets.UTF_8).length;
        ExecuteMessage request = execute(
                "r".repeat(maxProtocolLineBytes - smallestBytes + 1),
                "execution-1",
                "script",
                Map.of(),
                4096
        );
        String encodedRequest = codec.writeExecute(request);
        int requestBytes = encodedRequest.getBytes(StandardCharsets.UTF_8).length;
        ResultMessage expectedFailure = ResultMessage.failure(
                request.requestId(),
                request.executionId(),
                WorkerScriptFailure.runtime(new IllegalStateException("failure")).toProtocolError("groovy")
        );
        int failureBytes = codec.writeResult(expectedFailure).getBytes(StandardCharsets.UTF_8).length;
        assertEquals(maxProtocolLineBytes, requestBytes);
        assertTrue(failureBytes > maxProtocolLineBytes);
        String expectedReady = codec.writeReady(new ReadyMessage(
                ScriptProtocol.READY,
                ScriptProtocol.VERSION,
                "groovy",
                "worker-1"
        ));

        RunResult run = run((script, input) -> {
            throw WorkerScriptFailure.runtime(new IllegalStateException("failure"));
        }, lines(encodedRequest));

        assertEquals(1, run.exitCode());
        assertEquals(expectedReady + "\n", run.protocolOutput());
    }

    @Test
    void protocolViolationsExitNonZeroWithoutExecutingOrForgingResult() throws Exception {
        List<String> invalidLines = List.of(
                "{bad json}",
                codec.writeExecute(execute("request-1", "execution-1", "script", Map.of(), 4096))
                        .replace("\"script\":\"script\"", "\"script\":\"script\",\"unknown\":true"),
                codec.writeReady(new ReadyMessage(ScriptProtocol.READY, ScriptProtocol.VERSION,
                        "groovy", "other-worker")),
                codec.writeExecute(execute("request-1", "execution-1", "script", Map.of(), 4096))
                        .replace("\"protocolVersion\":2", "\"protocolVersion\":1")
        );

        for (String invalidLine : invalidLines) {
            AtomicInteger executions = new AtomicInteger();
            RunResult run = run((script, input) -> executions.incrementAndGet(), lines(invalidLine));

            assertEquals(1, run.exitCode(), invalidLine);
            assertEquals(0, executions.get(), invalidLine);
            assertEquals(1, run.protocolLines().size(), invalidLine);
            assertEquals("READY", codec.readReady(run.protocolLines().get(0)).type(), invalidLine);
        }
    }

    @Test
    void rejectsExecuteProtocolLineLargerThanTwoMiBBeforeExecution() throws Exception {
        int maxProtocolLineBytes = 2 * 1024 * 1024;
        ExecuteMessage request = execute(
                "request-1",
                "execution-1",
                "x".repeat(maxProtocolLineBytes),
                Map.of(),
                4096
        );
        String encoded = codec.writeExecute(request);
        int encodedBytes = encoded.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(encodedBytes > maxProtocolLineBytes);
        assertTrue(encodedBytes < 16 * 1024 * 1024);
        AtomicInteger executions = new AtomicInteger();

        RunResult run = run((script, input) -> executions.incrementAndGet(), lines(encoded));

        assertEquals(1, run.exitCode());
        assertEquals(0, executions.get());
        assertEquals(1, run.protocolLines().size());
        assertEquals("READY", codec.readReady(run.protocolLines().get(0)).type());
    }

    @Test
    void languageMismatchIsFatalAndDoesNotExecuteRequest() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        ExecuteMessage javascript = new ExecuteMessage(
                ScriptProtocol.EXECUTE,
                ScriptProtocol.VERSION,
                "request-1",
                "execution-1",
                "node-1",
                "javascript",
                "code-1",
                "1",
                "script",
                Map.of(),
                1000,
                4096
        );

        RunResult run = run((script, input) -> executions.incrementAndGet(),
                lines(codec.writeExecute(javascript)));

        assertEquals(1, run.exitCode());
        assertEquals(0, executions.get());
        assertEquals(1, run.protocolLines().size());
    }

    @Test
    void invalidPlainJsonResultsBecomeSafeRuntimeFailuresAndWorkerContinues() throws Exception {
        List<Object> cyclic = new ArrayList<>();
        cyclic.add(cyclic);
        AtomicInteger executions = new AtomicInteger();
        ExecutionStub fake = (script, input) -> switch (executions.getAndIncrement()) {
            case 0 -> cyclic;
            case 1 -> new Object();
            case 2 -> Double.POSITIVE_INFINITY;
            default -> Map.of("ok", true);
        };
        String requests = lines(
                codec.writeExecute(execute("request-1", "execution-1", "one", Map.of(), 4096)),
                codec.writeExecute(execute("request-2", "execution-2", "two", Map.of(), 4096)),
                codec.writeExecute(execute("request-3", "execution-3", "three", Map.of(), 4096)),
                codec.writeExecute(execute("request-4", "execution-4", "four", Map.of(), 4096))
        );

        RunResult run = run(fake, requests);

        assertEquals(0, run.exitCode());
        assertEquals(5, run.protocolLines().size());
        assertSafeFailure(codec.readResult(run.protocolLines().get(1)), "request-1", "execution-1",
                ScriptProtocolErrorCodes.RUNTIME, "Script execution failed", "runtime");
        assertSafeFailure(codec.readResult(run.protocolLines().get(2)), "request-2", "execution-2",
                ScriptProtocolErrorCodes.RUNTIME, "Script execution failed", "runtime");
        assertSafeFailure(codec.readResult(run.protocolLines().get(3)), "request-3", "execution-3",
                ScriptProtocolErrorCodes.RUNTIME, "Script execution failed", "runtime");
        assertTrue(codec.readResult(run.protocolLines().get(4)).success());
    }

    @Test
    void resultOutputIsCopiedBeforeItCrossesTheProtocolBoundary() throws Exception {
        Map<String, Object> mutable = new HashMap<>();
        mutable.put("value", "before");
        ExecutionStub fake = (script, input) -> mutable;

        RunResult run = run(fake,
                lines(codec.writeExecute(execute("request-1", "execution-1", "script", Map.of(), 4096))));
        mutable.put("value", "after");

        ResultMessage result = codec.readResult(run.protocolLines().get(1));
        assertEquals(Map.of("value", "before"), result.output());
    }

    @Test
    void checksSerializedResultLimitUsingUtf8BytesAndDoesNotRetryExpansion() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        ExecutionStub fake = (script, input) -> {
            executions.incrementAndGet();
            return Map.of("text", "\u4f60\u597d");
        };
        ResultMessage expected = ResultMessage.success(
                "request-1", "execution-1", Map.of("text", "\u4f60\u597d"));
        int exactUtf8Bytes = codec.writeResult(expected).getBytes(StandardCharsets.UTF_8).length;
        assertTrue(exactUtf8Bytes > codec.writeResult(expected).length());

        RunResult exact = run(fake, lines(codec.writeExecute(
                execute("request-1", "execution-1", "script", Map.of(), exactUtf8Bytes))));
        RunResult exceeded = run(fake, lines(codec.writeExecute(
                execute("request-2", "execution-2", "script", Map.of(), exactUtf8Bytes - 1))));

        assertTrue(codec.readResult(exact.protocolLines().get(1)).success());
        assertSafeFailure(codec.readResult(exceeded.protocolLines().get(1)), "request-2", "execution-2",
                ScriptProtocolErrorCodes.OUTPUT_LIMIT, "Script output exceeded limit", "output");
        assertEquals(2, executions.get());
    }

    @Test
    void rejectsSuccessfulResultLargerThanTwoMiBDespiteHigherRequestLimit() throws Exception {
        int maxProtocolLineBytes = 2 * 1024 * 1024;
        Map<String, Object> output = Map.of("text", "x".repeat(maxProtocolLineBytes));
        ResultMessage success = ResultMessage.success("request-1", "execution-1", output);
        int encodedBytes = codec.writeResult(success).getBytes(StandardCharsets.UTF_8).length;
        long requestLimit = 3L * 1024 * 1024;
        assertTrue(encodedBytes > maxProtocolLineBytes);
        assertTrue(encodedBytes < requestLimit);
        AtomicInteger executions = new AtomicInteger();

        RunResult run = run((script, input) -> {
            executions.incrementAndGet();
            return output;
        }, lines(codec.writeExecute(
                execute("request-1", "execution-1", "script", Map.of(), requestLimit))));

        assertEquals(0, run.exitCode());
        assertEquals(1, executions.get());
        assertEquals(2, run.protocolLines().size());
        assertSafeFailure(codec.readResult(run.protocolLines().get(1)), "request-1", "execution-1",
                ScriptProtocolErrorCodes.OUTPUT_LIMIT, "Script output exceeded limit", "output");
    }

    @Test
    void scriptFailuresAreSafeAndDoNotStopFollowingRequests() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        ExecutionStub fake = (script, input) -> switch (executions.getAndIncrement()) {
            case 0 -> throw WorkerScriptFailure.compile(new IllegalArgumentException(
                    "secret compile source and stack"));
            case 1 -> throw WorkerScriptFailure.runtime(new IllegalStateException(
                    "secret runtime input and output"));
            default -> Map.of("ok", true);
        };
        String requests = lines(
                codec.writeExecute(execute("request-1", "execution-1", "secret-script", Map.of("secret", 1), 4096)),
                codec.writeExecute(execute("request-2", "execution-2", "secret-script", Map.of("secret", 2), 4096)),
                codec.writeExecute(execute("request-3", "execution-3", "safe", Map.of(), 4096))
        );

        RunResult run = run(fake, requests);

        assertEquals(0, run.exitCode());
        assertEquals(4, run.protocolLines().size());
        assertSafeFailure(codec.readResult(run.protocolLines().get(1)), "request-1", "execution-1",
                ScriptProtocolErrorCodes.COMPILE, "Script compilation failed", "compile");
        assertSafeFailure(codec.readResult(run.protocolLines().get(2)), "request-2", "execution-2",
                ScriptProtocolErrorCodes.RUNTIME, "Script execution failed", "runtime");
        assertTrue(codec.readResult(run.protocolLines().get(3)).success());
        assertFalse(run.protocolOutput().contains("secret compile source"));
        assertFalse(run.protocolOutput().contains("secret runtime input"));
        assertFalse(run.protocolOutput().contains("secret-script"));
    }

    @Test
    void unexpectedExecutorFailureBecomesSafeRuntimeResult() throws Exception {
        ExecutionStub fake = (script, input) -> {
            throw new IllegalStateException("sensitive exception text");
        };

        RunResult run = run(fake,
                lines(codec.writeExecute(execute("request-1", "execution-1", "private-script", Map.of(), 4096))));

        assertEquals(0, run.exitCode());
        assertSafeFailure(codec.readResult(run.protocolLines().get(1)), "request-1", "execution-1",
                ScriptProtocolErrorCodes.RUNTIME, "Script execution failed", "runtime");
        assertFalse(run.protocolOutput().contains("sensitive exception text"));
        assertFalse(run.protocolOutput().contains("private-script"));
    }

    @Test
    void diagnosticsNeverPolluteProtocolStdout() throws Exception {
        ByteArrayOutputStream diagnosticBytes = new ByteArrayOutputStream();
        BoundedDiagnosticOutputStream diagnostics = new BoundedDiagnosticOutputStream(diagnosticBytes, 64);
        ExecutionStub fake = (script, input) -> {
            try {
                diagnostics.write("diagnostic-print\n".getBytes(StandardCharsets.UTF_8));
            } catch (java.io.IOException exception) {
                throw new AssertionError(exception);
            }
            return Map.of("ok", true);
        };
        ExecuteMessage request = execute("request-1", "execution-1", "script", Map.of(), 4096);
        ByteArrayOutputStream protocol = new ByteArrayOutputStream();
        WorkerRuntime runtime = new WorkerRuntime("groovy", "worker-1", fake, codec, diagnostics);

        int exitCode = runtime.run(
                new ByteArrayInputStream(lines(codec.writeExecute(request)).getBytes(StandardCharsets.UTF_8)),
                protocol
        );

        String protocolOutput = protocol.toString(StandardCharsets.UTF_8);
        assertEquals(0, exitCode);
        assertEquals("diagnostic-print\n", diagnosticBytes.toString(StandardCharsets.UTF_8));
        assertFalse(protocolOutput.contains("diagnostic-print"));
        assertEquals(2, protocolOutput.lines().count());
    }

    @Test
    void resetsDiagnosticByteLimitForEachRequest() throws Exception {
        ByteArrayOutputStream diagnosticBytes = new ByteArrayOutputStream();
        BoundedDiagnosticOutputStream diagnostics = new BoundedDiagnosticOutputStream(diagnosticBytes, 4);
        ExecutionStub fake = (script, input) -> {
            try {
                diagnostics.write(script.getBytes(StandardCharsets.UTF_8));
            } catch (java.io.IOException exception) {
                throw new AssertionError(exception);
            }
            return Map.of("ok", true);
        };
        String requests = lines(
                codec.writeExecute(execute("request-1", "execution-1", "first", Map.of(), 4096)),
                codec.writeExecute(execute("request-2", "execution-2", "second", Map.of(), 4096))
        );
        ByteArrayOutputStream protocol = new ByteArrayOutputStream();
        WorkerRuntime runtime = new WorkerRuntime("groovy", "worker-1", fake, codec, diagnostics);

        int exitCode = runtime.run(
                new ByteArrayInputStream(requests.getBytes(StandardCharsets.UTF_8)),
                protocol
        );

        String protocolOutput = protocol.toString(StandardCharsets.UTF_8);
        List<String> protocolLines = protocolOutput.lines().toList();
        assertEquals(0, exitCode);
        assertEquals("firsseco", diagnosticBytes.toString(StandardCharsets.UTF_8));
        assertEquals(3, protocolLines.size());
        assertEquals("READY", codec.readReady(protocolLines.get(0)).type());
        assertTrue(codec.readResult(protocolLines.get(1)).success());
        assertTrue(codec.readResult(protocolLines.get(2)).success());
    }

    @FunctionalInterface
    private interface ExecutionStub extends LanguageExecutor {
        @Override
        default void validate(String script) {
            throw new AssertionError("Unexpected validation request");
        }
    }

    private RunResult run(ExecutionStub executor, String input) {
        return run((LanguageExecutor) executor, input);
    }

    private RunResult run(LanguageExecutor executor, String input) {
        ByteArrayOutputStream protocol = new ByteArrayOutputStream();
        ByteArrayOutputStream diagnosticBytes = new ByteArrayOutputStream();
        WorkerRuntime runtime = new WorkerRuntime(
                "groovy",
                "worker-1",
                executor,
                codec,
                new BoundedDiagnosticOutputStream(diagnosticBytes, 1024)
        );
        int exitCode = runtime.run(
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                protocol
        );
        String protocolOutput = protocol.toString(StandardCharsets.UTF_8);
        return new RunResult(exitCode, protocolOutput, protocolOutput.lines().toList());
    }

    private ExecuteMessage execute(
            String requestId,
            String executionId,
            String script,
            Map<String, Object> input,
            long maxOutputBytes
    ) {
        return new ExecuteMessage(
                ScriptProtocol.EXECUTE,
                ScriptProtocol.VERSION,
                requestId,
                executionId,
                "node-1",
                "groovy",
                "code-1",
                "1",
                script,
                input,
                1000,
                maxOutputBytes
        );
    }

    private ValidateMessage validate(String requestId, String script) {
        return new ValidateMessage(
                ScriptProtocol.VALIDATE,
                ScriptProtocol.VERSION,
                requestId,
                "groovy",
                "code-1",
                "1",
                script
        );
    }

    private void assertSuccess(
            ResultMessage result,
            String requestId,
            String executionId,
            Object output
    ) {
        assertEquals(requestId, result.requestId());
        assertEquals(executionId, result.executionId());
        assertTrue(result.success());
        assertEquals(output, result.output());
        assertNull(result.error());
    }

    private void assertSafeFailure(
            ResultMessage result,
            String requestId,
            String executionId,
            String code,
            String message,
            String stage
    ) {
        assertEquals(requestId, result.requestId());
        assertEquals(executionId, result.executionId());
        assertFalse(result.success());
        assertNull(result.output());
        ProtocolError error = result.error();
        assertNotNull(error);
        assertEquals(code, error.code());
        assertEquals(message, error.message());
        assertFalse(error.retryable());
        assertEquals(Map.of("stage", stage, "language", "groovy"), error.details());
    }

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private record RunResult(int exitCode, String protocolOutput, List<String> protocolLines) {
    }
}
