/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.*;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.*;
import com.yicore.engine.dataaccess.DataAccessModels.ConnectorType;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.*;
import com.yicore.runtime.contract.FieldSchema;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.yicore.engine.flow.FlowModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowPreviewServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowDraftService drafts = mock(FlowDraftService.class);
    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DataOperationRepository operations = mock(DataOperationRepository.class);
    private final MutableComponentRegistry registry = new MutableComponentRegistry();
    private FlowPreviewService service;
    private Draft draft;
    @BeforeEach void setup() {
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(1L); user.setUserName("tester"); SecurityContext.set(user);
        var fields = new FieldBindingComponent(); registry.register(fields); registry.register(new FlowOutputComponent(fields));
        registry.register(new RuntimeComponent() {
            public String code() { return "dataOperation"; }
            public ComponentKind kind() { return ComponentKind.ACTION; }
            public ComponentContract contract() { return new ComponentContract(Set.of(), Set.of(), Map.of()); }
            public ComponentResult execute(ComponentRequest request) { fail("Preview must never execute a real data operation"); return null; }
        });
        var empty = Map.<String, Object>of("type", "object");
        var schema = Map.<String, Object>of("type", "object", "properties", Map.of("name", Map.of("type", "string"), "privateField", Map.of("type", "string", "x-sensitive", true)), "required", List.of("name", "privateField"));
        when(operations.require("customers", 1)).thenReturn(new DataOperationRepository.Artifact(3L, "customers", 1, "客户", "", ConnectorType.STATIC, null, Map.of(), new FieldSchema(empty), new FieldSchema(schema), "hash"));
        var document = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", empty, "outputSchema", schema,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "data", "kind", "DATA", "operationCode", "customers", "operationVersion", 1, "inputs", Map.of()),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", "data", "path", List.of("name"), "steps", List.of(Map.of("function", "TRIM", "version", 1))),
                                "privateField", Map.of("kind", "NODE", "nodeId", "data", "path", List.of("privateField"))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "data"), Map.of("id", "b", "source", "data", "target", "end"))), FlowDocument.class);
        draft = new Draft("7", "flow_7", "流程", 2, "draft-hash", document, List.of(), null, null, Set.of("flow:debug"));
        when(drafts.get(7L)).thenReturn(draft);
        var runtime = new DefaultRuntimeCompiler(registry, (code, version) -> null);
        service = new FlowPreviewService(drafts, new FlowSimulation(new FlowDocumentCompiler(json, mock(ComponentArtifactRepository.class), access, runtime, operations), json), access, json, jdbc);
    }
    @AfterEach void cleanup() { SecurityContext.clear(); }
    @Test void validatesTheRealGraphButExecutesOnlyMocksAndReturnsRedactedPublicResults() {
        var result = service.preview(7L, request(Map.of("data", Map.of("name", " Ada ", "privateField", "sensitive-sample"))));
        assertTrue(result.success(), result.diagnostics().toString());
        assertEquals(Map.of("name", "Ada", "privateField", "******"), result.output());
        assertEquals("SUCCEEDED", result.nodeStates().get("data"));
        verify(access).require(ResourceAccessService.Type.FLOW, 7L, "flow:debug");
        verify(access).requireByCode(ResourceAccessService.Type.OPERATION, "customers", "datasource:use");
        verify(drafts).get(7L); verifyNoMoreInteractions(drafts);
        assertFalse(json.valueToTree(result).toString().contains("sensitive-sample"));
    }
    @Test void rejectsMissingInvalidAndUnrecognizedMocksWithoutPerformingExternalWork() {
        assertEquals("MOCK_REQUIRED", service.preview(7, request(Map.of())).diagnostics().getFirst().code());
        assertEquals("MOCK_TYPE", service.preview(7, request(Map.of("data", Map.of("name", 42, "privateField", "private")))).diagnostics().getFirst().code());
        assertEquals(400, assertThrows(BizException.class, () -> service.preview(7, request(Map.of("data", Map.of("name", "Ada", "privateField", "x"), "unknown", Map.of())))).getCode());
        verifyNoInteractions(jdbc);
    }
    @Test void checksTheResourcePermissionBeforeLoadingPrivateDraftsAndRejectsStaleSnapshots() {
        assertEquals(409, assertThrows(BizException.class, () -> service.preview(7, new PreviewRequest(1, "draft-hash", Map.of(), Map.of()))).getCode());
        clearInvocations(drafts);
        doThrow(new BizException(403, "denied")).when(access).require(ResourceAccessService.Type.FLOW, 7L, "flow:debug");
        assertEquals(403, assertThrows(BizException.class, () -> service.preview(7, request(Map.of()))).getCode());
        verifyNoInteractions(drafts, jdbc);
    }
    private PreviewRequest request(Map<String, Map<String, Object>> mocks) { return new PreviewRequest(2, "draft-hash", Map.of(), mocks); }
}
