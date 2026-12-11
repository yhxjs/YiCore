/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.vo.YcExecStepVO;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import com.yicore.engine.flow.FlowDocument;
import org.springframework.jdbc.core.RowMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class BusinessTraceProjectionTest {
    @Test
    void graphUsesPinnedVersionAndOnlyProjectsLayoutIncludingLoopBodies() throws Exception {
        var json = new ObjectMapper();
        var document = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"default":"private-input"},"outputSchema":{},"nodes":[
                  {"id":"S_123456","name":"输入","kind":"START","x":120,"y":80},
                  {"id":"F_123456","name":"轮询","kind":"FOR","x":120,"y":200,
                   "config":{"password":"never-log-this-password"},"inputs":{"token":{"kind":"CONSTANT","value":"private-token"}},
                   "loop":{"maxIterations":3,"body":{"documentVersion":"2.0","nodes":[
                     {"id":"A_123456","name":"查询回执","kind":"ATOMIC","x":120,"y":200,"config":{"token":"never-log-this-token"}}
                   ],"edges":[]}}},
                  {"id":"I_123456","name":"判断","kind":"IF","x":120,"y":320},
                  {"id":"E_123456","name":"输出","kind":"END","x":120,"y":440}
                ],"edges":[{"id":"edge-true","source":"I_123456","target":"E_123456","port":"TRUE"}]}
                """, FlowDocument.class);
        var nodeMap = Map.of("__flow_S_123456_input", "S_123456", "__flow_F_123456_step", "F_123456",
                "__flow_A_123456_step", "A_123456", "__flow_I_123456_true", "I_123456");
        var jdbc = mock(JdbcTemplate.class);
        doReturn(List.of(new BusinessTraceProjection.Snapshot(document, nodeMap)))
                .when(jdbc).query(anyString(), any(RowMapper.class), eq("orders"), eq(7));
        var projection = new BusinessTraceProjection(jdbc, json);
        var graphs = projection.graphs("orders", "7", List.of());
        assertEquals(1, graphs.size());
        assertEquals("7", graphs.getFirst().chainVersion());
        assertEquals("__flow_S_123456_input", graphs.getFirst().document().nodes().getFirst().runtimeNodeId());
        assertEquals("查询回执", graphs.getFirst().document().nodes().get(1).body().nodes().getFirst().name());
        assertEquals("__flow_I_123456_true", graphs.getFirst().document().edges().getFirst().runtimeNodeId());
        assertFalse(json.writeValueAsString(graphs).contains("private-"));
        assertFalse(json.writeValueAsString(graphs).contains("never-log-this-"));
        assertFalse(json.writeValueAsString(graphs).contains("config"));

        var nested = new YcExecStepVO(); nested.setChainCode("orders"); nested.setChainVersion("7");
        nested.setNodeId("__flow_A_123456_step"); nested.setDetailJson("{}");
        projection.steps(List.of(nested), true);
        assertEquals("A_123456", nested.getNodeId());
        assertEquals("查询回执", nested.getNodeName());
        assertEquals("__flow_A_123456_step", nested.getRuntimeNodeId());
        verify(jdbc, org.mockito.Mockito.times(2)).query(anyString(), any(RowMapper.class), eq("orders"), eq(7));
    }

    @Test
    void publicStepsWithoutOwnVersionKeepPrivateDetailsHidden() {
        var jdbc = mock(JdbcTemplate.class);
        var projection = new BusinessTraceProjection(jdbc, new ObjectMapper());
        var step = new YcExecStepVO();
        step.setChainCode("root");
        step.setNodeId("private-node");
        step.setNodeName("private-name");
        step.setNodeType("SCRIPT");
        step.setDetailJson("{\"privateConfig\":\"secret\",\"publicOutput\":42}");
        step.setContextSnapshot("secret-context");

        projection.steps(List.of(step), false);

        assertNull(step.getNodeId());
        assertEquals("流程执行", step.getNodeName());
        assertNull(step.getNodeType());
        assertNull(step.getContextSnapshot());
        assertEquals("{\"publicOutput\":42}", step.getDetailJson());
        verifyNoInteractions(jdbc);
    }
}
