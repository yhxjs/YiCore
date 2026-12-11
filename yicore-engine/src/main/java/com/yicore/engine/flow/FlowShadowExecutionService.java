/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.DataOperationRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.contract.FieldSchema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.yicore.engine.flow.FlowModels.*;

/** Replays redacted business traces through the side-effect-free preview runtime. */
@Service
public final class FlowShadowExecutionService {
    private static final int MAX_TRACES = 10;
    private static final Set<String> ENVIRONMENTS = Set.of("development", "test", "production");
    private static final Set<String> EXTERNAL_NODES = Set.of("DATA", "COMPONENT", "ATOMIC", "SCRIPT");
    private static final Set<String> INPUT_DIAGNOSTICS = Set.of("INPUT_REQUIRED", "INPUT_TYPE", "INPUT_NULL", "INPUT_ADDITIONAL", "INPUT_VALUE");
    private static final Set<String> MOCK_DIAGNOSTICS = Set.of("MOCK_REQUIRED", "MOCK_TYPE", "MOCK_NULL", "MOCK_ADDITIONAL", "MOCK_VALUE");
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() { };
    private static final TypeReference<Map<String, String>> NODE_MAP = new TypeReference<>() { };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ResourceAccessService access;
    private final FlowSimulation simulation;
    private final DataOperationRepository operations;
    private final ComponentArtifactRepository components;

    public FlowShadowExecutionService(JdbcTemplate jdbc, ObjectMapper json,
            ResourceAccessService access, FlowSimulation simulation,
            DataOperationRepository operations, ComponentArtifactRepository components) {
        this.jdbc = jdbc;
        this.json = json;
        this.access = access;
        this.simulation = simulation;
        this.operations = operations;
        this.components = components;
    }

    public record ShadowCase(String sourceVersion, String startedAt, String status,
            int sensitiveFieldsOmitted, Boolean behaviorChanged) { }
    public record ShadowReport(int candidateVersion, String environmentCode, int scannedCount,
            int comparedCount, int behaviorChangedCount, boolean complete, List<ShadowCase> cases) {
        public ShadowReport { cases = List.copyOf(cases); }
    }

    public ShadowReport run(long flowId, int candidateVersion, String environmentCode) {
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:read");
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:debug");
        if (candidateVersion <= 0 || !ENVIRONMENTS.contains(environmentCode))
            throw new BizException(400, "候选版本或逻辑环境无效");

        Snapshot candidate = version(flowId, candidateVersion);
        List<Trace> traces = jdbc.query("""
                SELECT l.id, l.chain_version, l.request_json, l.response_json,
                    DATE_FORMAT(l.start_time, '%Y-%m-%d %H:%i:%s'), f.document_json, f.node_map_json
                FROM yc_exec_log l
                JOIN yc_chain c ON c.chain_name = l.chain_name AND c.id = ? AND c.del_flag = '0'
                JOIN yc_chain_draft d ON d.id = c.id AND d.owner_component_id IS NULL
                JOIN yc_flow_version f ON f.chain_id = c.id
                    AND f.version_no = CAST(l.chain_version AS UNSIGNED)
                JOIN yc_chain_version v ON v.chain_id = f.chain_id AND v.version_no = f.version_no
                    AND v.compiled_hash = f.compiled_hash
                WHERE l.environment_code = ? AND l.success = 1 AND l.trace_status = 'COMPLETE'
                    AND l.execute_mode IN ('biz', 'webhook', 'job')
                    AND l.start_time >= DATE_SUB(NOW(), INTERVAL 30 DAY)
                    AND l.request_json IS NOT NULL AND l.response_json IS NOT NULL
                ORDER BY l.start_time DESC, l.id DESC LIMIT ?
                """, (r, i) -> new Trace(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                r.getString(5), read(r.getString(6), FlowDocument.class), read(r.getString(7), NODE_MAP)),
                flowId, environmentCode, MAX_TRACES);

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        var cases = new ArrayList<ShadowCase>(traces.size());
        int compared = 0;
        int changed = 0;
        boolean complete = true;
        for (Trace trace : traces) {
            ShadowCase result;
            if (System.nanoTime() >= deadline) {
                result = new ShadowCase(trace.version(), trace.startedAt(), "NOT_RUN", 0, null);
            } else {
                result = compare(flowId, candidate, trace, deadline);
            }
            cases.add(result);
            if ("COMPARED".equals(result.status())) {
                compared++;
                if (Boolean.TRUE.equals(result.behaviorChanged())) changed++;
            } else complete = false;
        }
        audit(flowId, candidateVersion, environmentCode, cases.size(), compared, changed, complete);
        return new ShadowReport(candidateVersion, environmentCode, cases.size(), compared, changed, complete, cases);
    }

    private ShadowCase compare(long flowId, Snapshot candidate, Trace trace, long deadline) {
        try {
            Map<String, Object> request = read(trace.requestJson(), OBJECT);
            Map<String, Object> response = read(trace.responseJson(), OBJECT);
            if (!(response.get("output") instanceof Map<?, ?> rawOutput))
                return unavailable(trace, "TRACE_DATA_UNAVAILABLE", 0);

            Map<String, Object> sourceSchema = trace.document().inputSchema();
            FlowShadowRedactor.Result sourceInput = FlowShadowRedactor.remove(request, sourceSchema);
            FlowShadowRedactor.Result candidateInput = FlowShadowRedactor.remove(sourceInput.value(), candidate.document().inputSchema());
            Map<String, Object> sourceOutput = object(rawOutput);
            var mocks = recordedOutputs(trace);
            int inputOmitted = sourceInput.removedFields() + candidateInput.removedFields();
            if (mocks == null) return unavailable(trace, "RECORDED_OUTPUT_UNAVAILABLE", inputOmitted);

            var candidateMocks = new LinkedHashMap<String, RecordedOutput>();
            for (FlowDocument.Node node : FlowProtocol.nodes(candidate.document())) {
                if (!EXTERNAL_NODES.contains(node.kind())) continue;
                RecordedOutput recorded = mocks.get(node.id());
                if (recorded == null) return unavailable(trace, "RECORDED_OUTPUT_UNAVAILABLE", inputOmitted);
                Map<String, Object> schema = outputSchema(node);
                if (schema == null) return unavailable(trace, "RECORDED_OUTPUT_UNAVAILABLE", inputOmitted);
                FlowShadowRedactor.Result sanitized = FlowShadowRedactor.remove(recorded.values(), schema);
                candidateMocks.put(node.id(), new RecordedOutput(object(sanitized.value()),
                        recorded.removedFields() + sanitized.removedFields()));
            }

            int omitted = inputOmitted + candidateMocks.values().stream().mapToInt(RecordedOutput::removedFields).sum();
            var mockValues = new LinkedHashMap<String, Map<String, Object>>();
            candidateMocks.forEach((key, value) -> mockValues.put(key, value.values()));
            var requestForCandidate = new PreviewRequest(candidate.revision(), candidate.hash(), object(candidateInput.value()), mockValues);
            PreviewResult result = simulation.run(candidate.document(), candidate.code(), candidate.name(),
                    requestForCandidate, true, deadline);
            if (!result.success()) {
                boolean sensitiveInputNeeded = inputOmitted > 0 && result.diagnostics().stream()
                        .anyMatch(diagnostic -> INPUT_DIAGNOSTICS.contains(diagnostic.code()));
                if (sensitiveInputNeeded) return unavailable(trace, "SENSITIVE_INPUT_REQUIRED", omitted);
                boolean sensitiveOutputNeeded = omitted > inputOmitted && result.diagnostics().stream()
                        .anyMatch(diagnostic -> MOCK_DIAGNOSTICS.contains(diagnostic.code()));
                if (sensitiveOutputNeeded) return unavailable(trace, "SENSITIVE_OUTPUT_REQUIRED", omitted);
                return new ShadowCase(trace.version(), trace.startedAt(), "CANDIDATE_FAILED", omitted, true);
            }

            Object sourcePublicOutput = new FieldSchema(trace.document().outputSchema()).redact(sourceOutput);
            Object candidatePublicOutput = result.output();
            sourcePublicOutput = FlowShadowRedactor.remove(sourcePublicOutput, trace.document().outputSchema()).value();
            sourcePublicOutput = FlowShadowRedactor.remove(sourcePublicOutput, candidate.document().outputSchema()).value();
            candidatePublicOutput = FlowShadowRedactor.remove(candidatePublicOutput, trace.document().outputSchema()).value();
            candidatePublicOutput = FlowShadowRedactor.remove(candidatePublicOutput, candidate.document().outputSchema()).value();
            boolean behaviorChanged = !FieldSchema.equalJson(sourcePublicOutput, candidatePublicOutput);
            return new ShadowCase(trace.version(), trace.startedAt(), "COMPARED", omitted, behaviorChanged);
        } catch (RuntimeException invalid) {
            return unavailable(trace, "TRACE_DATA_UNAVAILABLE", 0);
        }
    }

    private Map<String, RecordedOutput> recordedOutputs(Trace trace) {
        List<OutputEvent> events = jdbc.query("""
                SELECT node_id, event_type, detail_json FROM yc_exec_step
                WHERE exec_id = ? AND event_type IN ('NODE_OUTPUT', 'NODE_SUCCEEDED')
                UNION
                SELECT node_id, event_type, detail_json FROM yc_exec_step_archive
                WHERE exec_id = ? AND event_type IN ('NODE_OUTPUT', 'NODE_SUCCEEDED')
                """, (r, i) -> new OutputEvent(r.getString(1), r.getString(2), r.getString(3)), trace.execId(), trace.execId());
        var byNode = new LinkedHashMap<String, RecordedOutput>();
        var seen = new java.util.HashSet<String>();
        Map<String, FlowDocument.Node> sourceNodes = new LinkedHashMap<>();
        FlowProtocol.nodes(trace.document()).forEach(node -> sourceNodes.put(node.id(), node));
        for (OutputEvent event : events) {
            String flowNodeId = trace.nodeMap().get(event.runtimeNodeId());
            FlowDocument.Node sourceNode = sourceNodes.get(flowNodeId);
            if (sourceNode == null || !EXTERNAL_NODES.contains(sourceNode.kind())) continue;
            String suffix = switch (sourceNode.kind()) {
                case "DATA" -> "data";
                case "COMPONENT" -> "call";
                case "ATOMIC", "SCRIPT" -> "project";
                default -> "";
            };
            String expectedEvent = "COMPONENT".equals(sourceNode.kind()) ? "NODE_SUCCEEDED" : "NODE_OUTPUT";
            if (!event.runtimeNodeId().equals("__flow_" + flowNodeId + "_" + suffix)
                    || !event.eventType().equals(expectedEvent)) continue;
            if (!seen.add(flowNodeId)) return null;
            try {
                Map<String, Object> detail = read(event.detailJson(), OBJECT);
                Object rawOutput = "COMPONENT".equals(sourceNode.kind())
                        ? detail.get("publicOutput") : detail.get("value");
                Map<String, Object> schema = outputSchema(sourceNode);
                if (!(rawOutput instanceof Map<?, ?> rawValue) || schema == null) return null;
                FlowShadowRedactor.Result sanitized = FlowShadowRedactor.remove(rawValue, schema);
                byNode.put(flowNodeId, new RecordedOutput(object(sanitized.value()), sanitized.removedFields()));
            } catch (RuntimeException invalid) { return null; }
        }
        return byNode;
    }

    private Map<String, Object> outputSchema(FlowDocument.Node node) {
        return switch (node.kind()) {
            case "DATA" -> node.operationCode() == null || node.operationVersion() == null ? null
                    : operations.require(node.operationCode(), node.operationVersion()).output().definition();
            case "COMPONENT" -> {
                if (node.componentCode() == null || node.componentVersion() == null) yield null;
                var definition = components.resolve(node.componentCode(), Integer.toString(node.componentVersion()));
                yield definition == null ? null : definition.contract().output().definition();
            }
            default -> node.outputSchema();
        };
    }

    private Snapshot version(long flowId, int version) {
        var rows = jdbc.query("""
                SELECT c.chain_name, f.display_name, f.draft_revision, f.document_hash, f.document_json
                FROM yc_flow_version f JOIN yc_chain_version v
                    ON v.chain_id = f.chain_id AND v.version_no = f.version_no AND v.compiled_hash = f.compiled_hash
                JOIN yc_chain c ON c.id = f.chain_id AND c.del_flag = '0'
                JOIN yc_chain_draft d ON d.id = c.id AND d.owner_component_id IS NULL
                WHERE f.chain_id = ? AND f.version_no = ?
                    AND JSON_EXTRACT(v.validate_report_json, '$.passed') = true
                """, (r, i) -> new Snapshot(r.getString(1), r.getString(2), r.getLong(3),
                r.getString(4), read(r.getString(5), FlowDocument.class)), flowId, version);
        if (rows.isEmpty()) throw new BizException(404, "指定的已校验流程版本不存在");
        return rows.getFirst();
    }

    private void audit(long flowId, int candidateVersion, String environment, int scanned,
            int compared, int changed, boolean complete) {
        var actor = PermissionGuard.requireUser();
        var details = Map.of("candidateVersion", candidateVersion, "environment", environment,
                "scannedCount", scanned, "comparedCount", compared,
                "behaviorChangedCount", changed, "complete", complete);
        jdbc.update("""
                INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id)
                VALUES (?, ?, 'flow:test:shadow', 'FLOW', ?, ?, ?)
                """, actor.getUserId(), actor.getUserName(), Long.toString(flowId), write(details),
                access.tenantId(ResourceAccessService.Type.FLOW, flowId));
    }

    private static ShadowCase unavailable(Trace trace, String status, int removed) {
        return new ShadowCase(trace.version(), trace.startedAt(), status, removed, null);
    }
    private static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> values)) throw new IllegalArgumentException("Expected object");
        var result = new LinkedHashMap<String, Object>();
        values.forEach((key, item) -> { if (key instanceof String name) result.put(name, item); });
        return result;
    }
    private <T> T read(String value, TypeReference<T> type) {
        try { return json.readValue(value, type); }
        catch (java.io.IOException invalid) { throw new IllegalArgumentException("Invalid stored execution summary", invalid); }
    }
    private <T> T read(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (java.io.IOException invalid) { throw new IllegalArgumentException("Invalid stored flow document", invalid); }
    }
    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }

    private record Snapshot(String code, String name, long revision, String hash, FlowDocument document) { }
    private record Trace(long execId, String version, String requestJson, String responseJson,
            String startedAt, FlowDocument document, Map<String, String> nodeMap) { }
    private record OutputEvent(String runtimeNodeId, String eventType, String detailJson) { }
    private record RecordedOutput(Map<String, Object> values, int removedFields) { }
}
