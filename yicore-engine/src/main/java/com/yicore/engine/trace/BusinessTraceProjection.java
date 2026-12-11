/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.domain.vo.YcTraceGraphVO;
import com.yicore.engine.flow.FlowDocument;
import com.yicore.runtime.contract.FieldSchema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.*;

/** Resolves business names against the executed version, never the current authoring draft. */
@Component
public final class BusinessTraceProjection {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public BusinessTraceProjection(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }
    public record Snapshot(FlowDocument document, Map<String, String> nodeMap) { }
    public Snapshot snapshot(String code, String version) {
        if (code == null || version == null || !version.matches("[1-9][0-9]{0,8}")) return null;
        var rows = jdbc.query("SELECT v.document_json, v.node_map_json FROM yc_flow_version v JOIN yc_chain c ON c.id = v.chain_id WHERE c.chain_name = ? AND v.version_no = ?",
                (r, i) -> new Snapshot(read(r.getString(1), FlowDocument.class), read(r.getString(2), new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() { })), code, Integer.parseInt(version));
        return rows.isEmpty() ? null : rows.getFirst();
    }
    public boolean projectValues(YcExecLogVO result) {
        return projectValues(result, snapshot(result.getChainName(), result.getChainVersion()));
    }
    public boolean projectValues(YcExecLogVO result, Snapshot snapshot) {
        if (snapshot == null) return false;
        try {
            if (result.getRequestJson() != null) result.setRequestJson(write(new FieldSchema(snapshot.document().inputSchema()).redact(read(result.getRequestJson(), Object.class))));
            if (result.getResponseJson() != null) {
                var response = json.readTree(result.getResponseJson());
                if (response.isObject() && response.has("output")) ((com.fasterxml.jackson.databind.node.ObjectNode) response).set("output",
                        json.valueToTree(new FieldSchema(snapshot.document().outputSchema()).redact(json.convertValue(response.get("output"), Object.class))));
                result.setResponseJson(write(response));
            }
        } catch (RuntimeException | java.io.IOException invalid) { result.setRequestJson(null); result.setResponseJson(null); }
        return true;
    }
    public void debug(com.yicore.engine.domain.vo.YcDebugResultVO result) {
        var snapshot = snapshot(result.getChainCode(), result.getChainVersion());
        if (snapshot != null) result.setData(new FieldSchema(snapshot.document().outputSchema()).redact(result.getData()));
    }
    /** Called only with event rows already scoped to the caller's implementation permissions. */
    public List<YcTraceGraphVO> graphs(String rootCode, String rootVersion, List<YcExecStepVO> visibleSteps) {
        var versions = new LinkedHashMap<String, String[]>();
        versions.put(rootCode + "@" + rootVersion, new String[] { rootCode, rootVersion });
        for (var step : visibleSteps) versions.putIfAbsent(step.getChainCode() + "@" + step.getChainVersion(),
                new String[] { step.getChainCode(), step.getChainVersion() });
        var graphs = new ArrayList<YcTraceGraphVO>();
        for (var version : versions.values()) {
            var definition = snapshot(version[0], version[1]);
            if (definition != null) graphs.add(new YcTraceGraphVO(version[0], version[1], graph(definition.document(), definition.nodeMap())));
        }
        return graphs;
    }
    static YcTraceGraphVO.Document graph(FlowDocument document, Map<String, String> nodeMap) {
        var nodes = document.nodes().stream().map(node -> new YcTraceGraphVO.Node(node.id(), node.name(), node.kind(), node.x(), node.y(),
                runtimeId(node, switch (node.kind()) { case "START" -> "input"; case "END" -> "output"; default -> "step"; }, nodeMap),
                runtimeId(node, "call", nodeMap), node.loop() == null ? null : graph(node.loop().body(), nodeMap),
                dataRefs(node, nodeMap, true), dataRefs(node, nodeMap, false))).toList();
        var edges = document.edges().stream().map(edge -> {
            var source = document.nodes().stream().filter(node -> node.id().equals(edge.source())).findFirst().orElseThrow();
            String suffix = switch (source.kind()) {
                case "IF" -> "TRUE".equals(edge.port()) ? "true" : "false";
                case "SWITCH" -> "DEFAULT".equals(edge.port()) ? "default" : "case" + source.cases().indexOf(edge.port());
                default -> "next";
            };
            return new YcTraceGraphVO.Edge(edge.id(), edge.source(), edge.target(), edge.port(), runtimeId(source, suffix, nodeMap));
        }).toList();
        return new YcTraceGraphVO.Document(nodes, edges);
    }
    private static String runtimeId(FlowDocument.Node node, String suffix, Map<String, String> nodeMap) {
        String id = "__flow_" + node.id() + "_" + suffix;
        return node.id().equals(nodeMap.get(id)) ? id : null;
    }
    private static List<YcTraceGraphVO.DataRef> dataRefs(FlowDocument.Node node, Map<String, String> nodeMap, boolean input) {
        String event = input ? "NODE_INPUT" : "NODE_OUTPUT";
        String field = "value";
        List<String> suffixes;
        switch (node.kind()) {
            case "COMPONENT" -> { suffixes = List.of("call"); event = input ? "NODE_STARTED" : "NODE_SUCCEEDED"; field = input ? "publicInput" : "publicOutput"; }
            case "START" -> suffixes = List.of("input");
            case "END" -> suffixes = List.of("output");
            case "MAP" -> suffixes = List.of("map");
            case "DATA" -> suffixes = List.of("data");
            case "ATOMIC", "SCRIPT" -> { suffixes = List.of(input ? "bindings" : "project"); event = "NODE_OUTPUT"; }
            case "FOR", "WHILE", "ITERATOR" -> { suffixes = input ? List.of("bindings") : List.of("collect", "initial"); event = "NODE_OUTPUT"; }
            case "COLLECTION" -> suffixes = List.of("list");
            case "HALT" -> suffixes = List.of("haltOutput");
            default -> suffixes = List.of();
        }
        var result = new ArrayList<YcTraceGraphVO.DataRef>();
        for (var suffix : suffixes) {
            var id = runtimeId(node, suffix, nodeMap);
            if (id != null) result.add(new YcTraceGraphVO.DataRef(id, event, field));
        }
        if (input && Set.of("DATA", "ATOMIC", "SCRIPT", "FOR", "WHILE", "ITERATOR").contains(node.kind())) {
            var bindings = runtimeId(node, "bindings", nodeMap);
            if (bindings != null) {
                if ("DATA".equals(node.kind())) result.add(new YcTraceGraphVO.DataRef(bindings, "NODE_OUTPUT", "value"));
                result.add(new YcTraceGraphVO.DataRef(bindings, "NODE_INPUT", "value"));
            }
        }
        return result;
    }
    private static Optional<FlowDocument.Node> findNode(FlowDocument document, String id) {
        for (var node : document.nodes()) {
            if (node.id().equals(id)) return Optional.of(node);
            if (node.loop() != null) {
                var nested = findNode(node.loop().body(), id);
                if (nested.isPresent()) return nested;
            }
        }
        return Optional.empty();
    }
    public void steps(List<YcExecStepVO> steps, boolean internal) {
        var snapshots = new HashMap<String, Snapshot>();
        for (var step : steps) {
            String code = step.getChainCode();
            String version = step.getChainVersion();
            String key = code + "@" + version;
            if (!snapshots.containsKey(key)) snapshots.put(key, snapshot(code, version));
            var definition = snapshots.get(key);
            String runtimeId = step.getNodeId();
            step.setRuntimeNodeId(internal ? runtimeId : null);
            if (definition != null && definition.nodeMap().containsKey(runtimeId)) {
                String id = definition.nodeMap().get(runtimeId);
                step.setNodeId(id);
                findNode(definition.document(), id).ifPresent(n -> { step.setNodeName(n.name()); step.setNodeType(n.kind()); });
            } else if (!internal) { step.setNodeId(null); step.setNodeName("流程执行"); step.setNodeType(null); }
            try {
                Map<String, Object> details = step.getDetailJson() == null ? Map.of() : read(step.getDetailJson(), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
                if (internal) {
                    if (details.get("callPath") instanceof List<?> path) step.setComponentPath(path.stream().filter(Map.class::isInstance).map(Map.class::cast)
                            .map(frame -> frame.get("componentCode") == null ? "子流程" : frame.get("componentCode") + " v" + frame.get("componentVersion")).toList());
                } else {
                    var safe = new LinkedHashMap<String, Object>();
                    for (String field : List.of("componentCode", "componentVersion", "publicInput", "publicOutput", "valuesOmitted",
                            "decisionRuleId", "decisionRuleHit", "decisionRuleSelected", "decisionHitPolicy",
                            "decisionEvaluationStart", "decisionEvaluationSummary", "decisionRuleIds",
                            "decisionResultCode", "decisionResultCodes", "decisionRuleReason")) {
                        if (details.containsKey(field)) safe.put(field, details.get(field));
                    }
                    step.setDetailJson(write(safe)); step.setContextSnapshot(null);
                    if (step.getErrorMsg() != null) step.setErrorMsg("该步骤执行失败，请凭轨迹编号联系维护者");
                }
            } catch (RuntimeException invalid) { step.setDetailJson(null); }
        }
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); } }
    private <T> T read(String value, Class<T> type) { try { return json.readValue(value, type); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); } }
    private <T> T read(String value, com.fasterxml.jackson.core.type.TypeReference<T> type) { try { return json.readValue(value, type); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); } }
}
