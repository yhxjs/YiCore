/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.context.ContextPath;
import com.yicore.runtime.value.PlainJsonValues;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class IrCodec {
    public static final String SCHEMA_VERSION = "1.1";
    private static final String SCHEMA_ERROR_CODE = "YC-COMPILE-SCHEMA";
    private static final Set<String> VARIABLE_TYPES = Set.of("string", "number", "boolean", "json", "list");
    private static final Set<NodeType> CONTAINER_TYPES = Set.of(
            NodeType.THEN, NodeType.WHEN, NodeType.IF, NodeType.SWITCH,
            NodeType.FOR, NodeType.WHILE, NodeType.ITERATOR, NodeType.PRE, NodeType.TRY
    );
    private static final Set<NodeType> LOOP_TYPES = Set.of(
            NodeType.FOR, NodeType.WHILE, NodeType.ITERATOR
    );

    private final ObjectMapper objectMapper;

    private static final IrCodec SHARED = new IrCodec();

    public static IrCodec shared() {
        return SHARED;
    }

    public static boolean supportedSchema(String version) { return SCHEMA_VERSION.equals(version); }

    public IrCodec() {
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    public IrDocument decode(String json) {
        try {
            JsonNode root = readRoot(json);
            validateRequiredJsonProperties(root);
            JsonNode schemaVersion = root.get("schemaVersion");
            if (!schemaVersion.isTextual() || !supportedSchema(schemaVersion.textValue())) {
                throw schemaError("Unsupported YiCore IR schemaVersion", null);
            }
            IrDocument document = objectMapper.treeToValue(root, IrDocument.class);
            validateDocument(document);
            return document;
        } catch (CompileException exception) {
            throw exception;
        } catch (IOException | IllegalArgumentException exception) {
            throw schemaError("Invalid YiCore IR document", exception);
        }
    }

    public String encode(IrDocument document) {
        try {
            validateDocument(document);
            JsonNode encoded = objectMapper.valueToTree(document);
            return objectMapper.writeValueAsString(encoded);
        } catch (CompileException exception) {
            throw exception;
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw schemaError("Unable to encode YiCore IR document", exception);
        }
    }

    private JsonNode readRoot(String json) throws IOException {
        if (json == null) {
            throw schemaError("YiCore IR document is required", null);
        }
        try (JsonParser parser = objectMapper.createParser(json)) {
            JsonNode root = objectMapper.readTree(parser);
            if (root == null || !root.isObject() || parser.nextToken() != null) {
                throw schemaError("YiCore IR document must be one JSON object", null);
            }
            return root;
        }
    }

    private static void validateDocument(IrDocument document) {
        if (document == null || !supportedSchema(document.schemaVersion())) {
            throw schemaError("Unsupported YiCore IR schemaVersion", null);
        }
        if (document.chain() == null
                || isBlank(document.chain().code())
                || isBlank(document.chain().name())
                || isBlank(document.chain().version())
                || document.chain().root() == null) {
            throw schemaError("YiCore IR chain identity and root are required", null);
        }
        NodeInventory inventory = new NodeInventory();
        collectNodes(document.chain().root(), inventory);
        validateVariables(document.chain().variables());
        validateUi(document.ui(), inventory);
    }

    private static void validateVariables(List<VariableDefinition> variables) {
        Set<String> paths = new HashSet<>();
        for (VariableDefinition variable : variables) {
            if (variable == null
                    || isBlank(variable.path())
                    || isBlank(variable.type())
                    || variable.direction() == null
                    || !VARIABLE_TYPES.contains(variable.type())
                    || !paths.add(variable.path())) {
                throw schemaError("Invalid variable definition", null);
            }
            String prefix = switch (variable.direction()) {
                case INPUT -> "input.";
                case OUTPUT -> "output.";
                case LOCAL -> "vars.";
            };
            if (!variable.path().startsWith(prefix)
                    || variable.path().length() == prefix.length()
                    || variable.required() && variable.direction() != VariableDirection.INPUT) {
                throw schemaError("Variable direction does not match its declaration", null);
            }
            try {
                ContextPath.parse(variable.path());
            } catch (IllegalArgumentException exception) {
                throw schemaError("Invalid variable context path", exception);
            }
            boolean custom = variable.mergePolicy() == MergePolicy.CUSTOM;
            if ((custom ? isBlank(variable.customStrategy()) : variable.customStrategy() != null)
                    || !matchesType(variable.type(), variable.defaultValue())) {
                throw schemaError("Invalid variable merge or default value", null);
            }
        }
    }

    private static boolean matchesType(String type, Object value) {
        if (value == null) {
            return true;
        }
        boolean matches = switch (type) {
            case "string" -> value instanceof String;
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            case "list" -> value instanceof List<?>;
            case "json" -> true;
            default -> false;
        };
        if (!matches) {
            return false;
        }
        try {
            PlainJsonValues.immutableCopy(value);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static void validateUi(UiMetadata ui, NodeInventory inventory) {
        if (ui == null) {
            throw schemaError("UI metadata is required", null);
        }
        if (!ui.positions().keySet().equals(inventory.nodeIds)) {
            throw schemaError("UI positions must cover exactly the document node IDs", null);
        }
        if (!inventory.nodeIds.containsAll(ui.notes().keySet())) {
            throw schemaError("UI notes contain an orphan node ID", null);
        }
        Set<String> collapsed = new HashSet<>();
        for (String id : ui.collapsedNodeIds()) {
            if (isBlank(id) || !collapsed.add(id) || !inventory.containerIds.contains(id)) {
                throw schemaError("UI collapsedNodeIds must reference unique containers", null);
            }
        }
        Set<String> annotationIds = new HashSet<>();
        for (UiTextAnnotation annotation : ui.annotations()) {
            if (annotation == null
                    || isBlank(annotation.id())
                    || !annotationIds.add(annotation.id())
                    || inventory.nodeIds.contains(annotation.id())
                    || annotation.text() == null
                    || annotation.text().length() > 255
                    || annotation.position() == null
                    || annotation.scopeOwnerNodeId() != null
                        && !inventory.loopIds.contains(annotation.scopeOwnerNodeId())) {
                throw schemaError("Invalid UI text annotation", null);
            }
        }
    }

    private static void collectNodes(NodeDefinition node, NodeInventory inventory) {
        if (node == null || isBlank(node.id()) || node.type() == null || !inventory.nodeIds.add(node.id())) {
            throw schemaError("Every IR node must have a unique id and type", null);
        }
        if (CONTAINER_TYPES.contains(node.type())) {
            inventory.containerIds.add(node.id());
        }
        if (LOOP_TYPES.contains(node.type())) {
            inventory.loopIds.add(node.id());
        }
        node.children().forEach(child -> collectNodes(child, inventory));
        collectOptional(node.body(), inventory);
        collectOptional(node.condition(), inventory);
        collectOptional(node.thenBranch(), inventory);
        collectOptional(node.elseBranch(), inventory);
        node.cases().values().forEach(child -> collectNodes(child, inventory));
        collectOptional(node.defaultCase(), inventory);
        collectOptional(node.catchBody(), inventory);
        collectOptional(node.finallyBody(), inventory);
    }

    private static void collectOptional(NodeDefinition node, NodeInventory inventory) {
        if (node != null) {
            collectNodes(node, inventory);
        }
    }

    private static void validateRequiredJsonProperties(JsonNode root) {
        requireObjectWith(root, "schemaVersion", "chain", "limits", "ui");
        JsonNode chain = root.get("chain");
        requireObjectWith(chain, "code", "name", "version", "root", "variables");
        validateNodeJson(chain.get("root"));
        JsonNode variables = chain.get("variables");
        if (!variables.isArray()) {
            throw schemaError("chain.variables must be an array", null);
        }
        for (JsonNode variable : variables) {
            requireObjectWith(variable,
                    "path", "type", "direction", "required", "defaultValue", "mergePolicy", "customStrategy", "description");
        }
        JsonNode limits = root.get("limits");
        requireObjectWith(limits,
                "timeoutMs", "maxIterations", "maxParallelism", "maxDepth", "maxNodeExecutions", "maxContextBytes");
        JsonNode ui = root.get("ui");
        requireObjectWith(ui, "positions", "viewport");
        JsonNode positions = ui.get("positions");
        if (!positions.isObject()) {
            throw schemaError("ui.positions must be an object", null);
        }
        positions.properties().forEach(entry -> requireObjectWith(entry.getValue(), "x", "y"));
        JsonNode notes = ui.get("notes");
        if (notes != null && !notes.isObject()) {
            throw schemaError("ui.notes must be an object", null);
        }
        JsonNode collapsedNodeIds = ui.get("collapsedNodeIds");
        if (collapsedNodeIds != null && !collapsedNodeIds.isArray()) {
            throw schemaError("ui.collapsedNodeIds must be an array", null);
        }
        JsonNode annotations = ui.get("annotations");
        if (annotations != null && !annotations.isNull()) {
            if (!annotations.isArray()) {
                throw schemaError("ui.annotations must be an array or null", null);
            }
            for (JsonNode annotation : annotations) {
                requireObjectWith(annotation, "id", "text", "position", "scopeOwnerNodeId");
                requireObjectWith(annotation.get("position"), "x", "y");
            }
        }
        requireObjectWith(ui.get("viewport"), "x", "y", "zoom");
    }

    private static void validateNodeJson(JsonNode node) {
        requireObjectWith(node, "id", "type");
        JsonNode extensions = node.get("extensions");
        if (extensions != null && (!extensions.isObject() || !extensions.isEmpty())) {
            throw schemaError("node extensions must be an empty object", null);
        }
        JsonNode scriptRef = node.get("scriptRef");
        if (scriptRef != null && !scriptRef.isNull()) {
            requireObjectWith(scriptRef, "scriptCode", "version", "functionLibraryVersion");
        }
        JsonNode resilience = node.get("resilience");
        if (resilience != null && !resilience.isNull()) {
            requireObjectWith(resilience, "timeoutMs", "maxRetries", "retryIntervalMs");
        }
        validateNodeArray(node.get("children"));
        validateNode(node.get("body"));
        validateNode(node.get("condition"));
        validateNode(node.get("thenBranch"));
        validateNode(node.get("elseBranch"));
        JsonNode cases = node.get("cases");
        if (cases != null) {
            if (!cases.isObject()) {
                throw schemaError("node cases must be an object", null);
            }
            cases.properties().forEach(entry -> validateNodeJson(entry.getValue()));
        }
        validateNode(node.get("defaultCase"));
        validateNode(node.get("catchBody"));
        validateNode(node.get("finallyBody"));
    }

    private static void validateNodeArray(JsonNode nodes) {
        if (nodes == null) {
            return;
        }
        if (!nodes.isArray()) {
            throw schemaError("node children must be an array", null);
        }
        for (JsonNode node : nodes) {
            validateNodeJson(node);
        }
    }

    private static void validateNode(JsonNode node) {
        if (node != null && !node.isNull()) {
            validateNodeJson(node);
        }
    }

    private static void requireObjectWith(JsonNode node, String... fieldNames) {
        if (node == null || !node.isObject()) {
            throw schemaError("IR object is required", null);
        }
        for (String fieldName : fieldNames) {
            if (!node.has(fieldName)) {
                throw schemaError("Missing required IR property '" + fieldName + "'", null);
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static CompileException schemaError(String message, Throwable cause) {
        return new CompileException(SCHEMA_ERROR_CODE, message, cause);
    }

    private static final class NodeInventory {
        private final Set<String> nodeIds = new HashSet<>();
        private final Set<String> containerIds = new HashSet<>();
        private final Set<String> loopIds = new HashSet<>();
    }
}
