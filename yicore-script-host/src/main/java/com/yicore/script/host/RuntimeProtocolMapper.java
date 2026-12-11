/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host;

import com.yicore.runtime.script.ScriptExecutionError;
import com.yicore.runtime.script.ScriptExecutionRequest;
import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;
import com.yicore.script.host.transport.ScriptHostFailure;

import java.util.Map;

public final class RuntimeProtocolMapper {
    private static final Map<String, ErrorDefinition> ERRORS = Map.ofEntries(
            Map.entry(ScriptProtocolErrorCodes.QUEUE_TIMEOUT,
                    new ErrorDefinition("Worker queue timed out", true, "queue")),
            Map.entry(ScriptProtocolErrorCodes.WORKER_START,
                    new ErrorDefinition("Worker failed to start", true, "startup")),
            Map.entry(ScriptProtocolErrorCodes.PROTOCOL,
                    new ErrorDefinition("Worker protocol failed", false, "protocol")),
            Map.entry(ScriptProtocolErrorCodes.COMPILE,
                    new ErrorDefinition("Script compilation failed", false, "compile")),
            Map.entry(ScriptProtocolErrorCodes.RUNTIME,
                    new ErrorDefinition("Script execution failed", false, "runtime")),
            Map.entry(ScriptProtocolErrorCodes.TIMEOUT,
                    new ErrorDefinition("Script execution timed out", false, "execution")),
            Map.entry(ScriptProtocolErrorCodes.OUTPUT_LIMIT,
                    new ErrorDefinition("Script output limit exceeded", false, "output")),
            Map.entry(ScriptProtocolErrorCodes.WORKER_EXIT,
                    new ErrorDefinition("Worker exited unexpectedly", true, "execution"))
    );

    public ExecuteMessage toExecute(ScriptExecutionRequest request, String script) {
        return new ExecuteMessage(
                ScriptProtocol.EXECUTE,
                ScriptProtocol.VERSION,
                request.requestId(),
                request.executionId(),
                request.nodeId(),
                request.language(),
                request.scriptCode(),
                request.version(),
                script,
                request.input(),
                request.timeoutMs(),
                request.maxOutputBytes()
        );
    }

    public ValidateMessage toValidate(ScriptValidationRequest request) {
        return new ValidateMessage(
                ScriptProtocol.VALIDATE,
                ScriptProtocol.VERSION,
                request.requestId(),
                request.language(),
                request.scriptCode(),
                request.version(),
                request.source()
        );
    }

    public ScriptExecutionResult toRuntime(ResultMessage result, String language) {
        if (result.success()) {
            return new ScriptExecutionResult(true, result.output(), null);
        }
        return failure(result.error().code(), language);
    }

    public ScriptValidationResult toRuntime(
            ValidationResultMessage result,
            String language
    ) {
        if (result.success()) {
            return new ScriptValidationResult(true, null);
        }
        return validationFailure(result.error().code(), language);
    }

    ScriptExecutionResult toRuntime(ScriptHostFailure failure, String language) {
        return failure(failure.code(), language);
    }

    ScriptValidationResult toValidation(ScriptHostFailure failure, String language) {
        return validationFailure(ScriptProtocolErrorCodes.PROTOCOL, language);
    }

    ScriptExecutionResult failure(String code, String language) {
        return new ScriptExecutionResult(false, null, error(code, language));
    }

    ScriptValidationResult validationFailure(String code, String language) {
        if (!ScriptProtocolErrorCodes.COMPILE.equals(code)
                && !ScriptProtocolErrorCodes.PROTOCOL.equals(code)) {
            throw new IllegalArgumentException("unsupported validation error code");
        }
        return new ScriptValidationResult(false, error(code, language));
    }

    private ScriptExecutionError error(String code, String language) {
        ErrorDefinition definition = ERRORS.get(code);
        if (definition == null) {
            throw new IllegalArgumentException("unsupported script protocol error code");
        }
        ScriptExecutionError error = new ScriptExecutionError(
                code,
                definition.message,
                definition.retryable,
                Map.of("stage", definition.stage, "language", language)
        );
        return error;
    }

    private record ErrorDefinition(String message, boolean retryable, String stage) {
    }
}
