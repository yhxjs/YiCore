/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProtocolCodecTest {
    private final ProtocolCodec codec = new ProtocolCodec();

    @Test
    void freezesProtocolVersionAndErrorCodes() {
        assertEquals(2, ScriptProtocol.VERSION);
        assertEquals("YC-SCRIPT-TIMEOUT", ScriptProtocolErrorCodes.TIMEOUT);
        assertEquals("YC-SCRIPT-QUEUE-TIMEOUT", ScriptProtocolErrorCodes.QUEUE_TIMEOUT);
        assertEquals("YC-SCRIPT-WORKER-START", ScriptProtocolErrorCodes.WORKER_START);
        assertEquals("YC-SCRIPT-PROTOCOL", ScriptProtocolErrorCodes.PROTOCOL);
        assertEquals("YC-SCRIPT-COMPILE", ScriptProtocolErrorCodes.COMPILE);
        assertEquals("YC-SCRIPT-RUNTIME", ScriptProtocolErrorCodes.RUNTIME);
        assertEquals("YC-SCRIPT-OUTPUT-LIMIT", ScriptProtocolErrorCodes.OUTPUT_LIMIT);
        assertEquals("YC-SCRIPT-WORKER-EXIT", ScriptProtocolErrorCodes.WORKER_EXIT);
    }

    @Test
    void readsWritesAndDispatchesReadySample() throws Exception {
        String sample = "{\"type\":\"READY\",\"protocolVersion\":2,\"language\":\"groovy\",\"workerId\":\"w1\"}";
        ReadyMessage message = new ReadyMessage("READY", 2, "groovy", "w1");

        assertEquals(sample, codec.writeReady(message));
        assertEquals(message, codec.readReady(sample));
        assertEquals(message, codec.read(sample));
    }

    @Test
    void readsWritesAndDispatchesExecuteSample() throws Exception {
        String sample = "{\"type\":\"EXECUTE\",\"protocolVersion\":2,\"requestId\":\"r1\","
                + "\"executionId\":\"e1\",\"nodeId\":\"n1\",\"language\":\"groovy\","
                + "\"scriptCode\":\"double\",\"version\":\"1\",\"script\":\"return input.total * 2\","
                + "\"input\":{\"total\":21},\"timeoutMs\":1000,\"maxOutputBytes\":1048576}";
        ExecuteMessage message = new ExecuteMessage(
                "EXECUTE", 2, "r1", "e1", "n1", "groovy", "double", "1",
                "return input.total * 2", Map.of("total", 21), 1000, 1048576
        );

        assertEquals(sample, codec.writeExecute(message));
        assertEquals(message, codec.readExecute(sample));
        assertEquals(message, codec.read(sample));
    }

    @Test
    void readsWritesAndDispatchesSuccessfulResultSample() throws Exception {
        String sample = "{\"type\":\"RESULT\",\"protocolVersion\":2,\"requestId\":\"r1\","
                + "\"executionId\":\"e1\",\"success\":true,\"output\":{\"value\":42}}";
        ResultMessage message = ResultMessage.success("r1", "e1", Map.of("value", 42));

        assertEquals(sample, codec.writeResult(message));
        assertEquals(message, codec.readResult(sample));
        assertEquals(message, codec.read(sample));
    }

    @Test
    void preservesJsonNullInSuccessfulResultSample() throws Exception {
        String sample = "{\"type\":\"RESULT\",\"protocolVersion\":2,\"requestId\":\"r1\","
                + "\"executionId\":\"e1\",\"success\":true,\"output\":null}";

        assertEquals(sample, codec.writeResult(ResultMessage.success("r1", "e1", null)));
        assertEquals(ResultMessage.success("r1", "e1", null), codec.readResult(sample));
    }

    @Test
    void readsWritesAndDispatchesFailedResultSample() throws Exception {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("stage", "compile");
        details.put("language", "groovy");
        String sample = "{\"type\":\"RESULT\",\"protocolVersion\":2,\"requestId\":\"r1\","
                + "\"executionId\":\"e1\",\"success\":false,\"error\":{"
                + "\"code\":\"YC-SCRIPT-COMPILE\",\"message\":\"Script compilation failed\","
                + "\"retryable\":false,\"details\":{\"stage\":\"compile\",\"language\":\"groovy\"}}}";
        ResultMessage message = ResultMessage.failure(
                "r1", "e1",
                new ProtocolError("YC-SCRIPT-COMPILE", "Script compilation failed", false, details)
        );

        assertEquals(sample, codec.writeResult(message));
        assertEquals(message, codec.readResult(sample));
        assertEquals(message, codec.read(sample));
    }

    @Test
    void readsWritesAndDispatchesValidateSample() throws Exception {
        String sample = "{\"type\":\"VALIDATE\",\"protocolVersion\":2,\"requestId\":\"r1\","
                + "\"language\":\"groovy\",\"scriptCode\":\"draft\",\"version\":\"3\","
                + "\"script\":\"return 42\"}";
        ValidateMessage message = new ValidateMessage(
                "VALIDATE", 2, "r1", "groovy", "draft", "3", "return 42");

        assertEquals(sample, codec.writeValidate(message));
        assertEquals(message, codec.readValidate(sample));
        assertInstanceOf(ValidateMessage.class, codec.read(sample));
    }

    @Test
    void readsWritesAndDispatchesValidationResults() throws Exception {
        String success = "{\"type\":\"VALIDATION_RESULT\",\"protocolVersion\":2,"
                + "\"requestId\":\"r1\",\"success\":true}";
        String failure = "{\"type\":\"VALIDATION_RESULT\",\"protocolVersion\":2,"
                + "\"requestId\":\"r2\",\"success\":false,\"error\":{"
                + "\"code\":\"YC-SCRIPT-COMPILE\",\"message\":\"Script compilation failed\","
                + "\"retryable\":false,\"details\":{\"stage\":\"compile\",\"language\":\"groovy\"}}}";
        ValidationResultMessage successMessage = ValidationResultMessage.success("r1");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("stage", "compile");
        details.put("language", "groovy");
        ValidationResultMessage failureMessage = ValidationResultMessage.failure(
                "r2", new ProtocolError("YC-SCRIPT-COMPILE", "Script compilation failed", false,
                        details));

        assertEquals(success, codec.writeValidationResult(successMessage));
        assertEquals(successMessage, codec.readValidationResult(success));
        assertEquals(failure, codec.writeValidationResult(failureMessage));
        assertEquals(failureMessage, codec.readValidationResult(failure));
    }

    @Test
    void rejectsUnknownFieldsBeforeRecordConstruction() {
        String line = "{\"type\":\"READY\",\"protocolVersion\":2,\"language\":\"groovy\","
                + "\"workerId\":\"w1\",\"extra\":1}";

        assertThrows(ProtocolException.class, () -> codec.readReady(line));
    }

    @Test
    void rejectsMissingFieldsWrongTypeWrongVersionAndUnknownMessage() {
        assertThrows(ProtocolException.class,
                () -> codec.readReady("{\"type\":\"READY\",\"protocolVersion\":2,\"language\":\"groovy\"}"));
        assertThrows(ProtocolException.class,
                () -> codec.readReady("{\"type\":\"RESULT\",\"protocolVersion\":2,\"language\":\"groovy\",\"workerId\":\"w1\"}"));
        assertThrows(ProtocolException.class,
                () -> codec.read("{\"type\":\"PING\",\"protocolVersion\":2}"));
        assertThrows(IllegalArgumentException.class,
                () -> new ReadyMessage("READY", 1, "groovy", "w1"));
        assertThrows(IllegalArgumentException.class,
                () -> new ReadyMessage("RESULT", 2, "groovy", "w1"));
        assertThrows(ProtocolException.class,
                () -> codec.read("{\"type\":\"VALIDATE\",\"protocolVersion\":1,\"requestId\":\"r\","
                        + "\"language\":\"groovy\",\"scriptCode\":\"s\",\"version\":\"1\",\"script\":\"\"}"));
        assertThrows(ProtocolException.class,
                () -> codec.read("{\"type\":\"VALIDATE\",\"protocolVersion\":2,\"requestId\":\"r\","
                        + "\"language\":\"groovy\",\"scriptCode\":\"s\",\"version\":\"1\",\"script\":\"\","
                        + "\"input\":{}}"));
    }

    @Test
    void constructorsRejectMissingFieldsInvalidLimitsAndNonFiniteInput() {
        assertThrows(IllegalArgumentException.class,
                () -> new ReadyMessage("READY", 2, " ", "w1"));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecuteMessage("EXECUTE", 2, "r", "e", "n", "groovy", "code", "1",
                        "return null", Map.of("unsafe", Double.NaN), 100, 1024));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecuteMessage("EXECUTE", 2, "r", "e", "n", "groovy", "code", "1",
                        "return null", Map.of(), 0, 1024));
        assertThrows(IllegalArgumentException.class,
                () -> new ProtocolError("", "message", false, Map.of()));
    }

    @Test
    void resultConstructorEnforcesSuccessFailureExclusivity() {
        ProtocolError error = new ProtocolError("YC-SCRIPT-RUNTIME", "Script execution failed", false, Map.of());

        assertThrows(IllegalArgumentException.class,
                () -> new ResultMessage("RESULT", 2, "r", "e", true, "output", error));
        assertThrows(IllegalArgumentException.class,
                () -> new ResultMessage("RESULT", 2, "r", "e", false, "output", error));
        assertThrows(IllegalArgumentException.class,
                () -> new ResultMessage("RESULT", 2, "r", "e", false, null, null));
        assertThrows(ProtocolException.class,
                () -> codec.readResult("{\"type\":\"RESULT\",\"protocolVersion\":2,\"requestId\":\"r\","
                        + "\"executionId\":\"e\",\"success\":true,\"output\":1,\"error\":null}"));
        assertThrows(IllegalArgumentException.class,
                () -> new ValidationResultMessage("VALIDATION_RESULT", 2, "r", true, error));
        assertThrows(IllegalArgumentException.class,
                () -> new ValidationResultMessage("VALIDATION_RESULT", 2, "r", false, null));
    }
}
