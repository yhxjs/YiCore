/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yicore.runtime.error.ErrorCodes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SemanticHasher {
    private final ObjectMapper objectMapper;

    public SemanticHasher() {
        objectMapper = new ObjectMapper()
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    public String hash(CompiledChain chain) {
        try {
            byte[] canonicalJson = objectMapper.writeValueAsBytes(canonicalChain(chain));
            return HexFormatHolder.HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalJson));
        } catch (JsonProcessingException | NoSuchAlgorithmException | IllegalArgumentException exception) {
            throw new CompileException(ErrorCodes.COMPILE_SCHEMA, "Unable to compute semantic hash", exception);
        }
    }

    private static Map<String, Object> canonicalChain(CompiledChain chain) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("code", chain.code());
        value.put("version", chain.version());
        value.put("limits", chain.limits());
        value.put("variables", chain.variables());
        value.put("root", canonicalNode(chain.root()));
        return value;
    }

    private static Object canonicalNode(CompiledNode node) {
        if (node == null) {
            return null;
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("id", node.sourceNodeId());
        value.put("type", node.type());
        putNodes(value, "children", node.children());
        putNode(value, "body", node.body());
        putNode(value, "condition", node.condition());
        putNode(value, "thenBranch", node.thenBranch());
        putNode(value, "elseBranch", node.elseBranch());
        if (!node.cases().isEmpty()) {
            List<Object> cases = new ArrayList<>(node.cases().size());
            node.cases().forEach((key, child) -> cases.add(Map.of(
                    "key", key,
                    "node", canonicalNode(child)
            )));
            value.put("cases", cases);
        }
        putNode(value, "defaultCase", node.defaultCase());
        putNode(value, "catchBody", node.catchBody());
        putNode(value, "finallyBody", node.finallyBody());
        put(value, "catchMatch", node.catchMatch());
        put(value, "catchAs", node.catchAs());
        put(value, "component", node.componentCode());
        put(value, "componentKind", node.componentKind());
        put(value, "config", node.config());
        put(value, "resilience", node.resilience());
        put(value, "whenMode", node.whenMode());
        put(value, "failurePolicy", node.failurePolicy());
        put(value, "times", node.times());
        put(value, "iterablePath", node.iterablePath());
        put(value, "itemVar", node.itemVar());
        put(value, "indexVar", node.indexVar());
        if (node.childChain() != null) {
            value.put("childSemanticHash", node.childChain().semanticHash());
        }
        put(value, "inputMap", node.inputMap());
        put(value, "outputMap", node.outputMap());
        put(value, "haltStatus", node.haltStatus());
        put(value, "haltMessage", node.haltMessage());
        put(value, "language", node.language());
        put(value, "scriptRef", node.scriptRef());
        put(value, "extensions", node.extensions());
        put(value, "readPaths", node.readPaths());
        put(value, "writePaths", node.writePaths());
        put(value, "conditionExpression", node.conditionExpression());
        put(value, "switchSelector", node.switchSelector());
        put(value, "breakTargetId", node.breakTargetId());
        if (node.componentInvocation() != null) value.put("componentInvocation", node.componentInvocation().semanticValue());
        return value;
    }

    private static void putNodes(Map<String, Object> target, String name, List<CompiledNode> nodes) {
        if (nodes.isEmpty()) {
            return;
        }
        List<Object> values = new ArrayList<>(nodes.size());
        for (CompiledNode node : nodes) {
            values.add(canonicalNode(node));
        }
        target.put(name, values);
    }

    private static void putNode(Map<String, Object> target, String name, CompiledNode node) {
        if (node != null) {
            target.put(name, canonicalNode(node));
        }
    }

    private static void put(Map<String, Object> target, String name, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String string && string.isBlank()) {
            return;
        }
        if (value instanceof java.util.Collection<?> collection && collection.isEmpty()) {
            return;
        }
        if (value instanceof Map<?, ?> map && map.isEmpty()) {
            return;
        }
        target.put(name, value);
    }

    private static final class HexFormatHolder {
        private static final java.util.HexFormat HEX = java.util.HexFormat.of();
    }
}
