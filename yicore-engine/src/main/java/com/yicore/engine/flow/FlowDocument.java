/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.ir.ExecutionLimits;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import java.util.List;
import java.util.Map;

/** Authoring source. Incomplete configuration is allowed here and diagnosed by FlowDocumentCompiler. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FlowDocument(String documentVersion, Map<String, Object> inputSchema, Map<String, Object> outputSchema,
        List<Node> nodes, List<Edge> edges, ExecutionLimits limits) {
    @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Node(String id, String name, String kind, @JsonSetter(nulls = Nulls.AS_EMPTY) double x,
            @JsonSetter(nulls = Nulls.AS_EMPTY) double y, String componentCode, Integer componentVersion,
            Map<String, Binding> inputs, Map<String, Object> outputSchema, Condition condition,
            String operationCode, Integer operationVersion, Collection collection,
            String capability, Map<String, Object> config, Map<String, Object> inputSchema,
            Loop loop, Script script, Binding selector, List<String> cases, String haltStatus) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Loop(Binding times, Binding source, @JsonSetter(nulls = Nulls.AS_EMPTY) int maxIterations, FlowDocument body) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Script(String code, String version, String language) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Collection(Binding source, @JsonSetter(nulls = Nulls.AS_EMPTY) int maxItems, String failurePolicy, List<List<String>> distinctPaths) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Edge(String id, String source, String target, String port) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
    /** Missing and explicit null remain separate; fallback applies only to missing references. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Binding(String kind, Object value, String nodeId, List<String> path, @JsonSetter(nulls = Nulls.AS_EMPTY) boolean hasDefault, Object defaultValue,
            List<Map<String, Object>> steps, Map<String, Binding> fields) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Condition(String logic, Binding left, String operator, Binding right, List<Condition> children) { @JsonAnySetter public void unknown(String name, Object value) { throw new IllegalArgumentException("不支持的协议字段: " + name); } }
}
