/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.vo;

import java.util.List;

/** Executed layout only: never expose bindings, scripts, connection configuration or schemas. */
public record YcTraceGraphVO(String chainCode, String chainVersion, Document document) {
    public record Document(List<Node> nodes, List<Edge> edges) { }
    public record Node(String id, String name, String kind, double x, double y,
            String runtimeNodeId, String callNodeId, Document body, List<DataRef> inputData, List<DataRef> outputData) { }
    public record DataRef(String runtimeNodeId, String eventType, String field) { }
    public record Edge(String id, String source, String target, String port, String runtimeNodeId) { }
}
