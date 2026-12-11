/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker;

import com.yicore.script.api.protocol.BoundedLineReader;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ProtocolException;
import com.yicore.script.api.protocol.ProtocolJsonValues;
import com.yicore.script.api.protocol.ReadyMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public final class WorkerRuntime {
    private static final int MAX_PROTOCOL_LINE_BYTES = 2 * 1024 * 1024;
    private static final int EXIT_SUCCESS = 0;
    private static final int EXIT_PROTOCOL_FAILURE = 1;

    private final String language;
    private final String workerId;
    private final LanguageExecutor executor;
    private final ProtocolCodec codec;
    private final BoundedDiagnosticOutputStream diagnostics;

    public WorkerRuntime(
            String language,
            String workerId,
            LanguageExecutor executor,
            ProtocolCodec codec,
            BoundedDiagnosticOutputStream diagnostics
    ) {
        this.language = requireNonBlank(language, "language");
        this.workerId = requireNonBlank(workerId, "workerId");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public int run(InputStream stdin, OutputStream protocolStdout) {
        Objects.requireNonNull(stdin, "stdin");
        Objects.requireNonNull(protocolStdout, "protocolStdout");
        BoundedLineReader reader = new BoundedLineReader(stdin, MAX_PROTOCOL_LINE_BYTES);
        try {
            writeLine(protocolStdout, codec.writeReady(new ReadyMessage(
                    ScriptProtocol.READY,
                    ScriptProtocol.VERSION,
                    language,
                    workerId
            )));

            String line;
            while ((line = reader.readLine()) != null) {
                Object request = codec.read(line);
                diagnostics.resetForRequest();
                if (request instanceof ExecuteMessage execute) {
                    if (!language.equals(execute.language())) {
                        return EXIT_PROTOCOL_FAILURE;
                    }
                    writeLine(protocolStdout, execute(execute));
                } else if (request instanceof ValidateMessage validate) {
                    if (!language.equals(validate.language())) {
                        return EXIT_PROTOCOL_FAILURE;
                    }
                    writeLine(protocolStdout, validate(validate));
                } else {
                    return EXIT_PROTOCOL_FAILURE;
                }
            }
            return EXIT_SUCCESS;
        } catch (IOException | IllegalArgumentException exception) {
            return EXIT_PROTOCOL_FAILURE;
        }
    }

    private String execute(ExecuteMessage request) throws ProtocolException {
        ResultMessage result;
        try {
            Object output = ProtocolJsonValues.immutableCopy(
                    executor.execute(request.script(), request.input())
            );
            result = ResultMessage.success(request.requestId(), request.executionId(), output);
        } catch (WorkerScriptFailure failure) {
            result = failure(request, failure);
        } catch (RuntimeException exception) {
            result = failure(request, WorkerScriptFailure.runtime(exception));
        }

        String encoded = codec.writeResult(result);
        if (result.success()) {
            byte[] encodedBytes = encoded.getBytes(StandardCharsets.UTF_8);
            if (encodedBytes.length > request.maxOutputBytes()
                    || encodedBytes.length > MAX_PROTOCOL_LINE_BYTES) {
                return codec.writeResult(failure(request, WorkerScriptFailure.outputLimit()));
            }
        }
        return encoded;
    }

    private ResultMessage failure(ExecuteMessage request, WorkerScriptFailure failure) {
        return ResultMessage.failure(
                request.requestId(),
                request.executionId(),
                failure.toProtocolError(language)
        );
    }

    private String validate(ValidateMessage request) throws ProtocolException {
        ValidationResultMessage result;
        try {
            executor.validate(request.script());
            result = ValidationResultMessage.success(request.requestId());
        } catch (WorkerScriptFailure | RuntimeException failure) {
            result = ValidationResultMessage.failure(
                    request.requestId(),
                    WorkerScriptFailure.compile(failure).toProtocolError(language)
            );
        }
        return codec.writeValidationResult(result);
    }

    private static void writeLine(OutputStream output, String line) throws IOException {
        byte[] encoded = line.getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_PROTOCOL_LINE_BYTES) {
            throw new ProtocolException(
                    "Protocol line exceeds maximum byte length of " + MAX_PROTOCOL_LINE_BYTES
            );
        }
        output.write(encoded);
        output.write('\n');
        output.flush();
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
