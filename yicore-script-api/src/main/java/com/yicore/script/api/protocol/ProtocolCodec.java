/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.protocol;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

public final class ProtocolCodec {
    private final ObjectMapper mapper;

    public ProtocolCodec() {
        JsonFactory factory = JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .build();
        this.mapper = JsonMapper.builder(factory)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .build();
    }

    public String writeReady(ReadyMessage message) throws ProtocolException {
        return writeValue(ScriptProtocol.requireNonNull(message, "message"));
    }

    public String writeExecute(ExecuteMessage message) throws ProtocolException {
        return writeValue(ScriptProtocol.requireNonNull(message, "message"));
    }

    public String writeResult(ResultMessage message) throws ProtocolException {
        ScriptProtocol.requireNonNull(message, "message");
        ObjectNode node = mapper.createObjectNode();
        node.put("type", message.type());
        node.put("protocolVersion", message.protocolVersion());
        node.put("requestId", message.requestId());
        node.put("executionId", message.executionId());
        node.put("success", message.success());
        if (message.success()) {
            node.set("output", mapper.valueToTree(message.output()));
        } else {
            node.set("error", mapper.valueToTree(message.error()));
        }
        return writeValue(node);
    }

    public String writeValidate(ValidateMessage message) throws ProtocolException {
        return writeValue(ScriptProtocol.requireNonNull(message, "message"));
    }

    public String writeValidationResult(ValidationResultMessage message) throws ProtocolException {
        ScriptProtocol.requireNonNull(message, "message");
        ObjectNode node = mapper.createObjectNode();
        node.put("type", message.type());
        node.put("protocolVersion", message.protocolVersion());
        node.put("requestId", message.requestId());
        node.put("success", message.success());
        if (!message.success()) {
            node.set("error", mapper.valueToTree(message.error()));
        }
        return writeValue(node);
    }

    public String write(Object message) throws ProtocolException {
        if (message instanceof ReadyMessage ready) {
            return writeReady(ready);
        }
        if (message instanceof ExecuteMessage execute) {
            return writeExecute(execute);
        }
        if (message instanceof ResultMessage result) {
            return writeResult(result);
        }
        if (message instanceof ValidateMessage validate) {
            return writeValidate(validate);
        }
        if (message instanceof ValidationResultMessage validationResult) {
            return writeValidationResult(validationResult);
        }
        throw new ProtocolException("Unsupported protocol message");
    }

    public ReadyMessage readReady(String line) throws ProtocolException {
        Object message = read(line);
        if (message instanceof ReadyMessage ready) {
            return ready;
        }
        throw new ProtocolException("Expected READY message");
    }

    public ExecuteMessage readExecute(String line) throws ProtocolException {
        Object message = read(line);
        if (message instanceof ExecuteMessage execute) {
            return execute;
        }
        throw new ProtocolException("Expected EXECUTE message");
    }

    public ResultMessage readResult(String line) throws ProtocolException {
        Object message = read(line);
        if (message instanceof ResultMessage result) {
            return result;
        }
        throw new ProtocolException("Expected RESULT message");
    }

    public ValidateMessage readValidate(String line) throws ProtocolException {
        Object message = read(line);
        if (message instanceof ValidateMessage validate) {
            return validate;
        }
        throw new ProtocolException("Expected VALIDATE message");
    }

    public ValidationResultMessage readValidationResult(String line) throws ProtocolException {
        Object message = read(line);
        if (message instanceof ValidationResultMessage validationResult) {
            return validationResult;
        }
        throw new ProtocolException("Expected VALIDATION_RESULT message");
    }

    public Object read(String line) throws ProtocolException {
        ObjectNode root = readObject(line);
        JsonNode type = root.get("type");
        if (type == null || !type.isTextual()) {
            throw new ProtocolException("Protocol message type is required");
        }
        return switch (type.textValue()) {
            case ScriptProtocol.READY -> convert(root, ReadyMessage.class);
            case ScriptProtocol.EXECUTE -> convert(root, ExecuteMessage.class);
            case ScriptProtocol.RESULT -> readResultObject(root);
            case ScriptProtocol.VALIDATE -> convert(root, ValidateMessage.class);
            case ScriptProtocol.VALIDATION_RESULT -> readValidationResultObject(root);
            default -> throw new ProtocolException("Unknown protocol message type");
        };
    }

    private ObjectNode readObject(String line) throws ProtocolException {
        if (line == null) {
            throw new ProtocolException("Protocol line must not be null");
        }
        try {
            JsonNode root = mapper.readTree(line);
            if (!(root instanceof ObjectNode object)) {
                throw new ProtocolException("Protocol message must be a JSON object");
            }
            return object;
        } catch (JsonProcessingException exception) {
            throw new ProtocolException("Invalid protocol JSON", exception);
        }
    }

    private ResultMessage readResultObject(ObjectNode root) throws ProtocolException {
        JsonNode successNode = root.get("success");
        if (successNode == null || !successNode.isBoolean()) {
            throw new ProtocolException("RESULT success must be boolean");
        }
        ObjectNode recordNode = root.deepCopy();
        if (successNode.booleanValue()) {
            if (!root.has("output") || root.has("error")) {
                throw new ProtocolException("Successful RESULT must contain only output");
            }
            recordNode.set("error", NullNode.instance);
        } else {
            if (!root.has("error") || root.has("output")) {
                throw new ProtocolException("Failed RESULT must contain only error");
            }
            recordNode.set("output", NullNode.instance);
        }
        return convert(recordNode, ResultMessage.class);
    }

    private ValidationResultMessage readValidationResultObject(ObjectNode root) throws ProtocolException {
        JsonNode successNode = root.get("success");
        if (successNode == null || !successNode.isBoolean()) {
            throw new ProtocolException("VALIDATION_RESULT success must be boolean");
        }
        ObjectNode recordNode = root.deepCopy();
        if (successNode.booleanValue()) {
            if (root.has("error")) {
                throw new ProtocolException("Successful VALIDATION_RESULT must not contain error");
            }
            recordNode.set("error", NullNode.instance);
        } else if (!root.has("error")) {
            throw new ProtocolException("Failed VALIDATION_RESULT must contain error");
        }
        return convert(recordNode, ValidationResultMessage.class);
    }

    private <T> T convert(ObjectNode root, Class<T> type) throws ProtocolException {
        try {
            return mapper.treeToValue(root, type);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new ProtocolException("Invalid " + type.getSimpleName(), exception);
        }
    }

    private String writeValue(Object value) throws ProtocolException {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new ProtocolException("Unable to encode protocol message", exception);
        }
    }
}
