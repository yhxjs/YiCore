/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.flow.*;
import com.yicore.engine.version.YcChainPublishService;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.IrCodec;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.nio.file.Path;
import java.util.*;
import static com.yicore.engine.flow.FlowModels.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FlowDraftMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final java.util.List<String> SCHEMAS = new java.util.ArrayList<>();
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        String schema = "yc_flow_it_" + UUID.randomUUID().toString().replace("-", "");
        SCHEMAS.add(schema);
        r.add("spring.datasource.url", () -> URL + schema + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("yicore.security.jwt-secret", () -> "flow-integration-secret-01234567890123456789"); r.add("yicore.security.bootstrap-token", () -> "flow-integration-bootstrap-0123456789");
        r.add("yicore.runtime.enabled", () -> "false");
        r.add("yicore.runtime.worker-jar", () -> Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + schema);
    }
    @AfterAll static void cleanup() { for (String schema : SCHEMAS) new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD)).execute("DROP DATABASE IF EXISTS " + schema); }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired FlowDraftService service;
    @Autowired FlowPreviewService preview;
    @Autowired YcChainPublishService publisher;
    @Autowired RuntimeCompiler compiler;
    @Autowired MutableComponentRegistry registry;
    @Autowired com.yicore.server.system.ResourceGrantManagementService grants;
    @Autowired com.yicore.engine.mapper.YcExecLogMapper executionLogs;
    @Autowired com.yicore.engine.runtime.registry.PublishedArtifactLoader artifacts;
    @BeforeEach void identity() {
        jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (9951, 'flow-author', 'unused'), (9952, 'flow-reader', 'unused')");
        jdbc.update("INSERT INTO yc_user_role VALUES (9951, 1)");
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(9951L); user.setUserName("flow-author"); user.setTokenVersion(1L); user.setSuperAdmin(true); SecurityContext.set(user);
    }
    @AfterEach void clear() { SecurityContext.clear(); }

    @Test void savesIncompleteGraphsWithRevisionConflictsAndLocatesValidationErrors() {
        var unfinished = new FlowDocument("2.0", Map.of("type", "object"), Map.of("type", "object"), List.of(), List.of(), null);
        long id = Long.parseLong(service.create(new SaveRequest("未完成", null, unfinished)));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_chain WHERE id = ?", Long.class, id));
        assertTrue(grants.candidates(com.yicore.engine.security.ResourceAccessService.Type.FLOW, "未完成", 1, null).getList().stream().anyMatch(r -> r.id().equals(Long.toString(id))));
        int roleRevision = jdbc.queryForObject("SELECT revision FROM yc_role WHERE id = 3", Integer.class);
        grants.save(3, com.yicore.engine.security.ResourceAccessService.Type.FLOW, Long.toString(id),
                new com.yicore.server.system.SystemModels.ResourceGrantRequest(roleRevision, Set.of("flow:read")));
        assertEquals(1, service.get(id).revision());
        var validation = service.validate(id, 1);
        assertFalse(validation.success()); assertEquals("BOUNDARY", validation.diagnostics().getFirst().code());
        assertEquals(validation.diagnostics(), service.get(id).diagnostics());
        service.save(id, new SaveRequest("完整", 1L, document("first")));
        assertEquals(409, assertThrows(BizException.class, () -> service.save(id, new SaveRequest("冲突", 1L, unfinished))).getCode());
        assertTrue(service.validate(id, 2).success());
    }

    @Test void publishesTheValidatedSnapshotAndRestoresAsANewDraft() {
        long id = Long.parseLong(service.create(new SaveRequest("订单流程", null, document("first"))));
        Validation valid = service.validate(id, 1); assertTrue(valid.success(), valid.diagnostics().toString());
        service.publish(id, publication(valid));
        assertEquals(1, service.get(id).publishedVersion());
        assertEquals(1, service.publishedContract(id).version());
        assertEquals(document("first").inputSchema(), service.publishedContract(id).inputSchema());
        assertEquals(Map.of("name", "first"), execute(id, 1).output());
        service.save(id, new SaveRequest("订单流程", 1L, document("second")));
        assertEquals(409, assertThrows(BizException.class, () -> service.publish(id, publication(valid))).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> publisher.publish(id, valid.version(), valid.compiledHash())).getCode());
        var second = service.validate(id, 2); service.publish(id, publication(second));
        assertEquals(Map.of("name", "first"), execute(id, 1).output());
        assertEquals(Map.of("name", "second"), execute(id, 2).output());
        assertEquals(3L, service.restore(id, 1, 2)); assertNull(service.get(id).validation());
        assertEquals(2, service.get(id).publishedVersion());
        var restored = service.validate(id, 3); service.publish(id, publication(restored));
        assertEquals(Map.of("name", "first"), execute(id, 3).output());
        assertEquals(3, service.versions(id).size());
    }

    @Test void draftOwnershipDoesNotGrantOperationsAndRevocationAppliesToSavedGraphs() {
        long id = Long.parseLong(service.create(new SaveRequest("私有草稿", null, document("private"))));
        var reader = new LoginUser(); reader.setTenantId(1L); reader.setUserId(9952L); reader.setUserName("flow-reader"); reader.setPermissions(Set.of("flow:read", "flow:edit")); SecurityContext.set(reader);
        assertEquals(0L, service.list("", 1).getTotal());
        assertEquals(403, assertThrows(BizException.class, () -> service.get(id)).getCode());
        jdbc.update("INSERT INTO yc_user_role VALUES (9952, 3)");
        jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, 'FLOW', ?, 'flow:read')", Long.toString(id));
        assertEquals(1L, service.list("", 1).getTotal()); assertEquals("私有草稿", service.get(id).name());
        assertEquals(403, assertThrows(BizException.class, () -> service.save(id, new SaveRequest("越权", 1L, document("bad")))).getCode());
        jdbc.update("DELETE FROM yc_resource_grant WHERE resource_id = ?", Long.toString(id));
        assertEquals(403, assertThrows(BizException.class, () -> service.get(id)).getCode());
    }

    @Test void previewsSavedDataProcessingWithoutCreatingVersionsAndPublishesTheSameSemantics() {
        var output = Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string")), "required", List.of("name"));
        var doc = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", Map.of("type", "object"), "outputSchema", output,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "seed", "kind", "MAP", "outputSchema", output,
                                "inputs", Map.of("name", Map.of("kind", "CONSTANT", "value", " Ada "))),
                        Map.of("id", "choice", "kind", "IF", "condition", Map.of("logic", "RULE", "left", Map.of("kind", "NODE", "nodeId", "seed", "path", List.of("name")), "operator", "NOT_NULL")),
                        Map.of("id", "jump", "kind", "JUMP"), Map.of("id", "skipped", "kind", "MAP", "outputSchema", output, "inputs", Map.of("name", Map.of("kind", "CONSTANT", "value", "should not execute"))),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", "seed", "path", List.of("name"), "steps", List.of(Map.of("function", "TRIM", "version", 1)))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "seed"), Map.of("id", "b", "source", "seed", "target", "choice"),
                        Map.of("id", "c", "source", "choice", "target", "jump", "port", "TRUE"), Map.of("id", "d", "source", "choice", "target", "skipped", "port", "FALSE"),
                        Map.of("id", "e", "source", "jump", "target", "end"), Map.of("id", "f", "source", "skipped", "target", "end"))), FlowDocument.class);
        long id = Long.parseLong(service.create(new SaveRequest("条件清洗", null, doc))); var saved = service.get(id);
        var result = preview.preview(id, new PreviewRequest(saved.revision(), saved.documentHash(), Map.of(), Map.of()));
        assertTrue(result.success(), result.diagnostics().toString());
        assertEquals(Map.of("name", "Ada"), result.output());
        assertEquals("SUCCEEDED", result.nodeStates().get("jump")); assertFalse(result.nodeStates().containsKey("skipped"));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_chain_version WHERE chain_id = ?", Long.class, id));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE resource_id = ? AND action_code = 'flow:preview'", Long.class, Long.toString(id)));
        assertEquals(saved.documentHash(), service.get(id).documentHash());
        var valid = service.validate(id, 1); assertTrue(valid.success(), valid.diagnostics().toString()); service.publish(id, publication(valid));
        assertEquals(result.output(), execute(id, valid.version()).output());
        assertEquals(409, assertThrows(BizException.class, () -> preview.preview(id, new PreviewRequest(1, "stale-hash", Map.of(), Map.of()))).getCode());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1})
    void unknownReconciliationPreservesConcurrentFinalizationInMysql(int stillPending) {
        long id = Long.parseLong(service.create(new SaveRequest("终态对账", null, document("done"))));
        var validation = service.validate(id, 1);
        assertTrue(validation.success());
        service.publish(id, publication(validation));
        String code = jdbc.queryForObject("SELECT chain_name FROM yc_chain WHERE id = ?", String.class, id);
        for (long logId : List.of(88101L, 88102L)) {
            var log = new com.yicore.engine.domain.po.YcExecLog();
            log.setId(logId); log.setTenantId(1L); log.setTraceId("reconcile-" + logId);
            log.setChainName(code); log.setChainVersion(Integer.toString(validation.version()));
            log.setTraceStatus("PENDING"); log.setStartTime(new Date(0));
            executionLogs.insert(log);
        }
        var snapshots = executionLogs.selectByIds(List.of(88101L, 88102L));
        for (long logId : stillPending == 1 ? List.of(88101L) : List.of(88101L, 88102L)) {
            jdbc.update("UPDATE yc_exec_log SET trace_status = 'COMPLETE', success = 1, response_json = ?, end_time = NOW(), duration_ms = 42, last_event_sequence = 8 WHERE id = ?",
                    "{\"name\":\"done\"}", logId);
        }
        var reconciler = new com.yicore.engine.trace.UnknownTraceReconciler(executionLogs, artifacts,
                java.time.Clock.systemUTC(), java.time.Duration.ZERO);
        assertEquals(stillPending, reconciler.reconcileBatch(snapshots));
        for (var snapshot : snapshots) {
            var persisted = executionLogs.selectById(snapshot.getId());
            assertEquals(persisted.getTraceStatus(), snapshot.getTraceStatus());
            assertEquals(persisted.getSuccess(), snapshot.getSuccess());
            assertEquals(persisted.getResponseJson(), snapshot.getResponseJson());
            assertEquals(persisted.getEndTime(), snapshot.getEndTime());
            assertEquals(persisted.getDurationMs(), snapshot.getDurationMs());
            assertEquals(persisted.getLastEventSequence(), snapshot.getLastEventSequence());
        }
    }

    private ExecutionResult execute(long id, int version) {
        var ir = IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, id, version));
        return new TreeChainRuntime(compiler, registry).execute(compiler.compile(ir), Map.of(), ExecutionOptions.defaults());
    }
    private static PublishRequest publication(Validation v) { return new PublishRequest(v.revision(), v.documentHash(), v.version(), v.compiledHash()); }
    private FlowDocument document(String value) {
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", Map.of("type", "object"), "outputSchema",
                Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string")), "required", List.of("name")),
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "CONSTANT", "value", value)))),
                "edges", List.of(Map.of("id", "edge", "source", "start", "target", "end"))), FlowDocument.class);
    }
}
