/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.DataAccessModels.ConnectorType;
import com.yicore.engine.dataaccess.DataOperationRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.ComponentDefinition;
import com.yicore.runtime.compile.ComponentInvocation;
import com.yicore.runtime.contract.FieldSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.yicore.engine.flow.FlowModels.PreviewRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowShadowExecutionServiceTest {
    private static final String HASH = "a".repeat(64);
    private static final String DOCUMENT = """
            {"documentVersion":"2.0",
             "inputSchema":{"type":"object","properties":{"customer":{"type":"string"},"secret":{"type":"string","x-sensitive":true}}},
             "outputSchema":{"type":"object","properties":{"name":{"type":"string"}}},
             "nodes":[{"id":"start","kind":"START"},
                       {"id":"data","kind":"DATA","operationCode":"customers","operationVersion":1},
                       {"id":"component","kind":"COMPONENT","componentCode":"pricing","componentVersion":1},
                       {"id":"end","kind":"END"}],
             "edges":[{"id":"a","source":"start","target":"data"},{"id":"b","source":"data","target":"component"},{"id":"c","source":"component","target":"end"}]}
            """;
    private static final Map<String, Object> EMPTY_SCHEMA = Map.of("type", "object", "properties", Map.of());
    private static final Map<String, Object> RECORDED_SCHEMA = Map.of("type", "object", "properties", Map.of(
            "name", Map.of("type", "string"), "private", Map.of("type", "string", "x-sensitive", true)));

    private final ObjectMapper json = new ObjectMapper();
    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final FlowSimulation simulation = mock(FlowSimulation.class);
    private final DataOperationRepository operations = mock(DataOperationRepository.class);
    private final ComponentArtifactRepository components = mock(ComponentArtifactRepository.class);

    @BeforeEach
    void setUp() {
        var user = new LoginUser();
        user.setTenantId(1L);
        user.setUserId(1L);
        user.setUserName("tester");
        SecurityContext.set(user);
        when(access.tenantId(ResourceAccessService.Type.FLOW, 7L)).thenReturn(1L);
        when(operations.require("customers", 1)).thenReturn(new DataOperationRepository.Artifact(1L,
                "customers", 1, "Customers", "", ConnectorType.STATIC, null, Map.of(),
                new FieldSchema(EMPTY_SCHEMA), new FieldSchema(RECORDED_SCHEMA), HASH));
        ComponentDefinition definition = mock(ComponentDefinition.class);
        when(definition.contract()).thenReturn(new ComponentInvocation("pricing", "1",
                new FieldSchema(EMPTY_SCHEMA), new FieldSchema(Map.of("type", "object", "properties", Map.of(
                        "tier", Map.of("type", "string"), "private", Map.of("type", "string", "x-sensitive", true))))));
        when(components.resolve("pricing", "1")).thenReturn(definition);
        when(simulation.run(any(), anyString(), anyString(), any(PreviewRequest.class), eq(true), anyLong()))
                .thenReturn(new FlowModels.PreviewResult("preview", true, 1,
                        Map.of("name", "buyer"), List.of(), Map.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContext.clear();
    }

    @Test
    void shadowRunRemovesSensitiveInputAndRecordedOutputBeforeSimulation() throws Exception {
        FlowDocument source = json.readValue(DOCUMENT, FlowDocument.class);
        var candidateInput = Map.<String, Object>of("type", "object", "properties", Map.of(
                "customer", Map.of("type", "string", "x-sensitive", true),
                "secret", Map.of("type", "string", "x-sensitive", true)));
        FlowDocument candidate = new FlowDocument(source.documentVersion(), candidateInput, source.outputSchema(),
                source.nodes(), source.edges(), source.limits());
        JdbcTemplate jdbc = jdbc(candidate, source, List.of(
                new Output("__flow_data_data", "NODE_OUTPUT", "{\"value\":{\"name\":\"buyer\",\"private\":\"PRIVATE-DATA\"}}"),
                new Output("__flow_component_call", "NODE_SUCCEEDED", "{\"publicOutput\":{\"tier\":\"gold\",\"private\":\"PRIVATE-COMPONENT\"}}")));
        var service = new FlowShadowExecutionService(jdbc, json, access, simulation, operations, components);

        var report = service.run(7L, 2, "production");

        verify(operations, atLeastOnce()).require("customers", 1);
        verify(components, atLeastOnce()).resolve("pricing", "1");
        assertTrue(report.complete(), report.cases().toString());
        assertEquals(1, report.comparedCount());
        assertEquals("COMPARED", report.cases().getFirst().status());
        assertEquals(4, report.cases().getFirst().sensitiveFieldsOmitted());
        var request = org.mockito.ArgumentCaptor.forClass(PreviewRequest.class);
        verify(simulation).run(eq(candidate), eq("orders"), eq("Orders"), request.capture(), eq(true), anyLong());
        assertTrue(request.getValue().input().isEmpty());
        assertEquals(Map.of("data", Map.of("name", "buyer"), "component", Map.of("tier", "gold")), request.getValue().mocks());
        String serializedRequest = json.valueToTree(request.getValue()).toString();
        assertFalse(serializedRequest.contains("PRIVATE"));
        assertTrue(serializedRequest.contains("buyer"));
        assertFalse(json.valueToTree(report).toString().contains("secret"));
    }

    @Test
    void missingRecordedOutputSkipsTheCandidateRuntime() throws Exception {
        FlowDocument document = json.readValue(DOCUMENT, FlowDocument.class);
        var service = new FlowShadowExecutionService(jdbc(document, document, List.of()), json, access,
                simulation, operations, components);

        var report = service.run(7L, 2, "production");

        assertFalse(report.complete());
        assertEquals("RECORDED_OUTPUT_UNAVAILABLE", report.cases().getFirst().status());
        verifyNoInteractions(simulation);
    }

    @Test
    void ignoresRecordedOutputsForExternalStepsRemovedFromTheCandidate() throws Exception {
        FlowDocument source = json.readValue(DOCUMENT, FlowDocument.class);
        FlowDocument candidate = new FlowDocument(source.documentVersion(), source.inputSchema(), source.outputSchema(),
                List.of(source.nodes().getFirst(), source.nodes().getLast()),
                List.of(new FlowDocument.Edge("only", "start", "end", null)), source.limits());
        var events = List.of(
                new Output("__flow_data_data", "NODE_OUTPUT", "{\"value\":{\"name\":\"buyer\",\"private\":\"PRIVATE-DATA\"}}"),
                new Output("__flow_component_call", "NODE_SUCCEEDED", "{\"publicOutput\":{\"tier\":\"gold\",\"private\":\"PRIVATE-COMPONENT\"}}"));
        var service = new FlowShadowExecutionService(jdbc(candidate, source, events), json,
                access, simulation, operations, components);

        var report = service.run(7L, 2, "production");

        assertTrue(report.complete());
        var request = org.mockito.ArgumentCaptor.forClass(PreviewRequest.class);
        verify(simulation).run(eq(candidate), eq("orders"), eq("Orders"), request.capture(), eq(true), anyLong());
        assertTrue(request.getValue().mocks().isEmpty());
    }

    private JdbcTemplate jdbc(FlowDocument candidate, FlowDocument source, List<Output> outputs) throws Exception {
        String candidateDocument = json.writeValueAsString(candidate);
        String sourceDocument = json.writeValueAsString(source);
        return mock(JdbcTemplate.class, invocation -> {
            String method = invocation.getMethod().getName();
            if ("update".equals(method)) return 1;
            if (!"query".equals(method)) return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);

            String sql = invocation.getArgument(0);
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = (RowMapper<Object>) invocation.getArgument(1);
            List<ResultSet> rows = new ArrayList<>();
            if (sql.contains("SELECT c.chain_name")) {
                rows.add(row("orders", "Orders", 2L, HASH, candidateDocument));
            } else if (sql.contains("SELECT l.id")) {
                rows.add(row(101L, "1", "{\"customer\":\"buyer\",\"secret\":\"PRIVATE-INPUT\"}",
                        "{\"output\":{\"name\":\"buyer\"}}", "2026-12-10 12:00:00", sourceDocument,
                        "{\"__flow_data_data\":\"data\",\"__flow_component_call\":\"component\"}"));
            } else if (sql.contains("SELECT node_id, event_type, detail_json")) {
                for (Output output : outputs) rows.add(row(output.nodeId(), output.eventType(), output.detailJson()));
            } else {
                throw new AssertionError("Unexpected SQL query: " + sql);
            }
            var result = new ArrayList<Object>(rows.size());
            for (int i = 0; i < rows.size(); i++) result.add(mapper.mapRow(rows.get(i), i));
            return result;
        });
    }

    private static ResultSet row(Object... values) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString(anyInt())).thenAnswer(invocation -> {
            Object value = values[invocation.<Integer>getArgument(0) - 1];
            return value == null ? null : String.valueOf(value);
        });
        when(row.getLong(anyInt())).thenAnswer(invocation -> {
            Object value = values[invocation.<Integer>getArgument(0) - 1];
            return value instanceof Number number ? number.longValue() : 0L;
        });
        return row;
    }

    private record Output(String nodeId, String eventType, String detailJson) { }
}
