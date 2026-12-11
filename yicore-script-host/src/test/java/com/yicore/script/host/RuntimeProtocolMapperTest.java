/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host;

import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ProtocolError;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import com.yicore.script.host.transport.ScriptHostFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeProtocolMapperTest {
    @ParameterizedTest
    @MethodSource("errorCases")
    void sanitizesEveryStableProtocolError(
            String code,
            String message,
            boolean retryable,
            String stage
    ) {
        RuntimeProtocolMapper mapper = new RuntimeProtocolMapper();
        ProtocolError untrusted = new ProtocolError(
                code,
                "secret worker failure",
                !retryable,
                Map.of("stage", "forged", "pid", 42, "stderr", "secret")
        );

        ScriptExecutionResult mapped = mapper.toRuntime(
                ResultMessage.failure("request-1", "execution-1", untrusted),
                "groovy"
        );

        assertEquals(false, mapped.success());
        assertEquals(code, mapped.error().code());
        assertEquals(message, mapped.error().message());
        assertEquals(retryable, mapped.error().retryable());
        assertEquals(Map.of("stage", stage, "language", "groovy"), mapped.error().details());
    }

    @Test
    void mapsSuccessAndBuildsAnExactExecuteMessage() {
        RuntimeProtocolMapper mapper = new RuntimeProtocolMapper();
        ScriptExecutionRequest request = request();

        ExecuteMessage wire = mapper.toExecute(request, "return input.value");
        ScriptExecutionResult mapped = mapper.toRuntime(
                ResultMessage.success("request-1", "execution-1", Map.of("ok", true)),
                "groovy"
        );

        assertEquals("EXECUTE", wire.type());
        assertEquals(2, wire.protocolVersion());
        assertEquals(request.requestId(), wire.requestId());
        assertEquals(request.executionId(), wire.executionId());
        assertEquals(request.nodeId(), wire.nodeId());
        assertEquals(request.language(), wire.language());
        assertEquals(request.scriptCode(), wire.scriptCode());
        assertEquals(request.version(), wire.version());
        assertEquals("return input.value", wire.script());
        assertEquals(request.input(), wire.input());
        assertEquals(request.timeoutMs(), wire.timeoutMs());
        assertEquals(request.maxOutputBytes(), wire.maxOutputBytes());
        assertTrue(mapped.success());
        assertEquals(Map.of("ok", true), mapped.output());
        assertNull(mapped.error());
    }

    @Test
    void mapsValidationRequestsAndSanitizesValidationResults() {
        RuntimeProtocolMapper mapper = new RuntimeProtocolMapper();
        ScriptValidationRequest request = validationRequest();

        ValidateMessage wire = mapper.toValidate(request);
        ScriptValidationResult success = mapper.toRuntime(
                ValidationResultMessage.success("request-1"), "groovy");
        ScriptValidationResult failure = mapper.toRuntime(
                ValidationResultMessage.failure(
                        "request-1",
                        new ProtocolError(
                                "YC-SCRIPT-COMPILE",
                                "secret worker failure",
                                true,
                                Map.of("stderr", "secret")
                        )
                ),
                "groovy"
        );

        assertEquals("VALIDATE", wire.type());
        assertEquals(2, wire.protocolVersion());
        assertEquals(request.requestId(), wire.requestId());
        assertEquals(request.language(), wire.language());
        assertEquals(request.scriptCode(), wire.scriptCode());
        assertEquals(request.version(), wire.version());
        assertEquals(request.source(), wire.script());
        assertTrue(success.success());
        assertNull(success.error());
        assertEquals(false, failure.success());
        assertEquals("YC-SCRIPT-COMPILE", failure.error().code());
        assertEquals("Script compilation failed", failure.error().message());
        assertEquals(false, failure.error().retryable());
        assertEquals(Map.of("stage", "compile", "language", "groovy"),
                failure.error().details());
    }

    @Test
    void validationModelsRejectInvalidStateAndUnsupportedErrorCodes() {
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationRequest(
                        " ", "groovy", "script-1", "1", "return 1"));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationRequest(
                        "request-1", " ", "script-1", "1", "return 1"));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationRequest(
                        "request-1", "groovy", " ", "1", "return 1"));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationRequest(
                        "request-1", "groovy", "script-1", " ", "return 1"));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationRequest(
                        "request-1", "groovy", "script-1", "1", null));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationResult(true, new com.yicore.runtime.script.ScriptExecutionError(
                        "YC-SCRIPT-COMPILE", "compile", false, Map.of())));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationResult(false, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ScriptValidationResult(false, new com.yicore.runtime.script.ScriptExecutionError(
                        "YC-SCRIPT-RUNTIME", "runtime", false, Map.of())));
    }

    @Test
    void mapsEveryValidationTransportFailureToProtocol() {
        ScriptValidationResult result = new RuntimeProtocolMapper().toValidation(
                ScriptHostFailure.queueTimeout(), "js");

        assertEquals(false, result.success());
        assertEquals("YC-SCRIPT-PROTOCOL", result.error().code());
        assertEquals("Worker protocol failed", result.error().message());
        assertEquals(Map.of("stage", "protocol", "language", "js"),
                result.error().details());
    }

    private static Stream<Arguments> errorCases() {
        return Stream.of(
                Arguments.of("YC-SCRIPT-QUEUE-TIMEOUT", "Worker queue timed out", true, "queue"),
                Arguments.of("YC-SCRIPT-WORKER-START", "Worker failed to start", true, "startup"),
                Arguments.of("YC-SCRIPT-PROTOCOL", "Worker protocol failed", false, "protocol"),
                Arguments.of("YC-SCRIPT-COMPILE", "Script compilation failed", false, "compile"),
                Arguments.of("YC-SCRIPT-RUNTIME", "Script execution failed", false, "runtime"),
                Arguments.of("YC-SCRIPT-TIMEOUT", "Script execution timed out", false, "execution"),
                Arguments.of("YC-SCRIPT-OUTPUT-LIMIT", "Script output limit exceeded", false, "output"),
                Arguments.of("YC-SCRIPT-WORKER-EXIT", "Worker exited unexpectedly", true, "execution")
        );
    }

    static ScriptExecutionRequest request() {
        return new ScriptExecutionRequest(
                "request-1",
                "execution-1",
                "node-1",
                "groovy",
                "script-1",
                "1",
                Map.of("value", 7),
                1_000,
                4_096
        );
    }

    static ScriptValidationRequest validationRequest() {
        return new ScriptValidationRequest(
                "request-1",
                "groovy",
                "script-1",
                "3",
                "return 42"
        );
    }
}
