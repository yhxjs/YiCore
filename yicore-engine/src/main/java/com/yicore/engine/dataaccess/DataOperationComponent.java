/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.yicore.runtime.component.*;
import com.yicore.runtime.context.ContextPath;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public final class DataOperationComponent implements RuntimeComponent {
    private final DataOperationRepository operations;
    private final ConnectionService connections;
    private final DataConnectorRegistry connectors;
    public DataOperationComponent(DataOperationRepository operations, ConnectionService connections, DataConnectorRegistry connectors) {
        this.operations = operations; this.connections = connections; this.connectors = connectors;
    }
    @Override public String code() { return "dataOperation"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() {
        return new ComponentContract(Set.of("input", "vars"), Set.of(), Map.of("required", List.of("operationCode", "operationVersion", "definitionHash", "source")));
    }
    public void validateReference(Map<String, Object> config) {
        var operation = operations.require(config); source(config);
        if (operation.connectionId() != null && connections.snapshot(operation.connectionId()).type() != operation.type()) throw new IllegalArgumentException("连接类型不匹配");
    }
    @Override public ComponentResult execute(ComponentRequest request) {
        check(request);
        var operation = request.resources().snapshot(DataOperationRepository.Artifact.class,
                ConnectorValues.text(request.config(), "operationCode") + "@" + request.config().get("operationVersion") + ":" + request.config().get("definitionHash"),
                () -> operations.require(request.config()));
        Map<String, Object> input = ConnectorValues.object(operation.input().normalizeInput(request.input().get(source(request.config()))));
        request.traceData().input(operation.input(), input);
        ConnectionSnapshot connection = operation.connectionId() == null ? null : request.resources().snapshot(ConnectionSnapshot.class,
                operation.connectionId() + "@" + request.resources().environmentCode(),
                () -> connections.snapshot(operation.connectionId(), request.resources().environmentCode()));
        try {
            Object result = connectors.require(operation.type()).fetch(connection, operation.definition(), input,
                    Math.min(10_000, request.deadline().remaining().toMillis()));
            check(request);
            SampleSchema.checkBudget(result, 0);
            var envelope = new LinkedHashMap<String, Object>(); envelope.put("data", result);
            Object output = operation.output().projectOutput(envelope);
            request.traceData().output(operation.output(), output);
            return new ValueResult(output);
        } catch (RuntimeException failure) {
            check(request);
            DataAccessDiagnostics.warn("datasource:execute", operation.id(), operation.connectionId(),
                    connection == null ? null : connection.revision(), request.executionId(), failure);
            // Driver/HTTP errors can contain SQL, addresses, credentials and response bodies.
            throw new IllegalStateException("数据操作执行失败，请检查数据契约、连接状态和执行限额");
        }
    }
    private static String source(Map<String, Object> config) {
        String source = ConnectorValues.text(config, "source");
        if (!Set.of("input", "vars").contains(ContextPath.parse(source).namespace())) throw new IllegalArgumentException("数据操作输入来源无效");
        return source;
    }
    private static void check(ComponentRequest r) { r.cancellation().throwIfCancelled(r.nodeId()); r.deadline().throwIfExpired(r.nodeId()); }
}
