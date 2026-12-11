/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.dataaccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.dataaccess.*;
import com.yicore.engine.flow.*;
import com.yicore.runtime.budget.*;
import com.yicore.runtime.component.*;
import com.yicore.runtime.context.*;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.trace.NodeDataCapture;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DataAccessMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33417/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SUFFIX = UUID.randomUUID().toString().replace("-", ""), SCHEMA = "yc_data_it_" + SUFFIX,
            EXTERNAL = "yc_external_it_" + SUFFIX, ROTATED = "yc_rotated_it_" + SUFFIX;
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    private static final Map<String, Object> EMPTY = Map.of("type", "object");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> URL + SCHEMA + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("yicore.security.jwt-secret", () -> "data-integration-secret-01234567890123456789"); r.add("yicore.security.bootstrap-token", () -> "data-integration-bootstrap-0123456789");
        r.add("yicore.datasource.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("yicore.runtime.enabled", () -> "false");
        r.add("yicore.runtime.worker-jar", () -> java.nio.file.Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + SCHEMA);
    }
    @BeforeAll static void externalDatabases() {
        external(EXTERNAL).execute("CREATE TABLE customer (id INT PRIMARY KEY, name VARCHAR(50))");
        external(EXTERNAL).update("INSERT INTO customer VALUES (1, 'original')");
        external(ROTATED).execute("CREATE TABLE customer (id INT PRIMARY KEY, name VARCHAR(50))");
        external(ROTATED).update("INSERT INTO customer VALUES (1, 'rotated')");
    }
    @AfterAll static void cleanup() {
        var root = new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD));
        for (String db : List.of(SCHEMA, EXTERNAL, ROTATED)) root.execute("DROP DATABASE IF EXISTS " + db);
    }
    private static JdbcTemplate external(String name) { return new JdbcTemplate(new DriverManagerDataSource(URL + name + OPTIONS, USER, PASSWORD)); }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired ConnectionService connections;
    @Autowired DataOperationService operations;
    @Autowired DataOperationComponent component;
    @Autowired DataOperationRepository repository;
    @Autowired FlowDraftService flows;
    @Autowired RuntimeCompiler compiler;
    @Autowired MutableComponentRegistry registry;
    @Autowired com.yicore.engine.security.ResourceAccessService access;
    @Autowired com.yicore.engine.datasource.security.DataSourceConfigCipher cipher;
    @Autowired com.yicore.server.system.TenantManagementService tenants;
    @BeforeEach void identity() {
        jdbc.update("INSERT IGNORE INTO yc_user(id, username, password_hash) VALUES (9961, 'data-author', 'unused'), (9962, 'data-consumer', 'unused')");
        jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9961, 1), (9962, 3)");
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(9961L); user.setUserName("data-author"); user.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = 9961", Long.class)); user.setSuperAdmin(true); SecurityContext.set(user);
    }
    @AfterEach void clear() { SecurityContext.clear(); }

    @Test void connectionTestKeepsItsTenantUntilTheAuditIsWritten() {
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = 9961");
        SecurityContext.get().setTokenVersion(jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = 9961", Long.class));
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (9964, 'test-transfer', '连接迁移租户')");
        long id = Long.parseLong(connections.save(null, mysql(EXTERNAL, null)));
        var connector = mock(DataConnector.class);
        when(connector.descriptor()).thenReturn(new MySqlDataConnector(null, json).descriptor());
        doAnswer(invocation -> {
            assertEquals(400, assertThrows(BizException.class, () -> tenants.assign(
                    com.yicore.engine.security.ResourceAccessService.Type.CONNECTION, id,
                    new com.yicore.server.system.TenantManagementService.Assignment(9964L, 1L))).getCode());
            return null;
        }).when(connector).test(any());
        var testing = new ConnectionService(jdbc, json, access, cipher, new DataConnectorRegistry(List.of(connector)));

        assertTrue(testing.test(id));
        assertEquals(1L, jdbc.queryForObject("SELECT tenant_id FROM yc_audit_log WHERE action_code = 'connection:test' AND resource_id = ?", Long.class, Long.toString(id)));
        tenants.assign(com.yicore.engine.security.ResourceAccessService.Type.CONNECTION, id,
                new com.yicore.server.system.TenantManagementService.Assignment(9964L, 1L));
        assertEquals(9964L, access.tenantId(com.yicore.engine.security.ResourceAccessService.Type.CONNECTION, id));
    }

    @Test void crossTenantConnectionAndOperationAuditsBelongToTheResourceTenant() {
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (9963, 'data-audit', '数据审计租户')");
        var actor = SecurityContext.get(); actor.setTenantId(9963L);
        long connection = Long.parseLong(connections.save(null, mysql(EXTERNAL, null)));
        var request = staticOperation("auditOperation", Map.of("name", "original"));
        long operation = Long.parseLong(operations.save(null, request));
        jdbc.update("DELETE FROM yc_audit_log WHERE resource_id IN (?, ?)", Long.toString(connection), Long.toString(operation));

        actor.setTenantId(1L);
        connections.save(connection, mysql(EXTERNAL, 1L));
        assertTrue(connections.test(connection));
        operations.save(operation, new OperationRequest(request.code(), "跨租户更新", request.description(), request.type(),
                null, request.definition(), request.inputSchema(), request.outputSchema(), 1L));
        operations.publish(operation, 2);
        assertTrue(operations.preview(operation, new PreviewRequest(Map.of(), false, null)).success());
        assertFalse(operations.preview(operation, new PreviewRequest(Map.of(), false, Collections.nCopies(1001, "large"))).success());
        operations.delete(operation, 3);

        var events = jdbc.queryForList("SELECT actor_id, actor_name, action_code, tenant_id FROM yc_audit_log WHERE resource_id IN (?, ?)",
                Long.toString(connection), Long.toString(operation));
        assertEquals(7, events.size());
        assertEquals(Set.of("connection:save", "connection:test", "datasource:save", "datasource:publish", "datasource:preview", "datasource:delete"),
                events.stream().map(event -> event.get("action_code")).collect(java.util.stream.Collectors.toSet()));
        events.forEach(event -> {
            assertEquals(9963L, ((Number) event.get("tenant_id")).longValue());
            assertEquals(9961L, ((Number) event.get("actor_id")).longValue());
            assertEquals("data-author", event.get("actor_name"));
        });
        actor.setSuperAdmin(false); actor.setTenantId(9963L); actor.setPermissions(Set.of("system:audit:read"));
        var audit = new com.yicore.server.system.AuditQueryService(jdbc);
        assertEquals(7, audit.list("", 1, 30).getTotal());
        actor.setTenantId(1L);
        assertTrue(audit.list("", 1, 100).getList().stream().noneMatch(event ->
                Set.of(Long.toString(connection), Long.toString(operation)).contains(event.resourceId())));
    }

    @Test void catalogMatchesPublishedNamesAndCodesWithinAuthorizedOperations() {
        long visible = Long.parseLong(operations.save(null, new OperationRequest("lookupCustomer", "目录客户", "", ConnectorType.STATIC, null,
                Map.of("data", Map.of("name", "visible")), EMPTY, output(), null)));
        operations.publish(visible, 1);
        long hidden = Long.parseLong(operations.save(null, staticOperation("lookupPrivate", Map.of("name", "private"))));
        operations.publish(hidden, 1);
        operations.save(null, staticOperation("lookupDraft", Map.of("name", "draft")));
        assertEquals(List.of("lookupCustomer"), operations.catalog("客户", 1).getList().stream().map(OperationContract::code).toList());
        assertEquals(List.of("lookupCustomer"), operations.catalog(" lookupCus ", 1).getList().stream().map(OperationContract::code).toList());
        assertEquals(2, operations.catalog("lookup", 1).getTotal());
        for (String permission : List.of("datasource:read", "datasource:use")) jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, 'OPERATION', ?, ?)", Long.toString(visible), permission);
        var consumer = new LoginUser(); consumer.setTenantId(1L); consumer.setUserId(9962L); consumer.setUserName("data-consumer"); consumer.setPermissions(Set.of("datasource:read", "datasource:use")); SecurityContext.set(consumer);
        assertEquals(List.of("lookupCustomer"), operations.catalog("lookup", 1).getList().stream().map(OperationContract::code).toList());
        assertEquals(1, operations.catalog("lookup", 1).getTotal());
        assertEquals(1, operations.catalog("目录客户", 1).getTotal());
        assertTrue(operations.catalog("lookupPrivate", 1).getList().isEmpty());
        assertTrue(operations.catalog("lookupDraft", 1).getList().isEmpty());
    }

    @Test void publishedOperationAndFlowRemainStableWhileDraftChangesAndReferencesPreventDeletion() throws Exception {
        var draft = staticOperation("stable", Map.of("name", "first")); long id = Long.parseLong(operations.save(null, draft));
        var first = operations.publish(id, 1); assertEquals(1, first.version());
        var input = mock(ReadOnlyContext.class); when(input.get("input")).thenReturn(Map.of());
        assertEquals(Map.of("data", Map.of("name", "first")), run(first, input, new ExecutionResources()));
        long flowId = Long.parseLong(flows.create(new FlowModels.SaveRequest("使用固定数据操作", null, dataFlow(first))));
        var valid = flows.validate(flowId, 1); assertTrue(valid.success(), valid.diagnostics().toString());
        flows.publish(flowId, new FlowModels.PublishRequest(valid.revision(), valid.documentHash(), valid.version(), valid.compiledHash()));
        operations.save(id, new OperationRequest(draft.code(), draft.name(), "", draft.type(), null, Map.of("data", Map.of("name", "second")), EMPTY, draft.outputSchema(), 2L));
        var second = operations.publish(id, 3); assertEquals(2, second.version()); assertNotEquals(first.definitionHash(), second.definitionHash());
        assertEquals(Map.of("data", Map.of("name", "first")), run(first, input, new ExecutionResources()));
        assertEquals(Map.of("data", Map.of("name", "second")), run(second, input, new ExecutionResources()));
        var ir = IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, flowId, valid.version()));
        assertFalse(IrCodec.shared().encode(ir).contains("second"));
        var execution = new TreeChainRuntime(compiler, registry).execute(compiler.compile(ir), Map.of(), ExecutionOptions.defaults());
        assertEquals(ExecutionStatus.SUCCEEDED, execution.status(), String.valueOf(execution.error()));
        assertEquals(Map.of("name", "first"), execution.output());
        assertEquals(409, assertThrows(BizException.class, () -> operations.delete(id, 4)).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> operations.publish(id, 1)).getCode());
    }
    @Test void externalDatabaseIsSeparateAndConnectionRotationTakesEffectOnNextExecution() {
        long connection = Long.parseLong(connections.save(null, mysql(EXTERNAL, null)));
        connections.saveEnvironmentMapping(connection, new EnvironmentConnectionMapping("production", Long.toString(connection), Long.toString(connection)));
        assertTrue(connections.test(connection));
        var draft = new OperationRequest("queryCustomer", "客户查询", "", ConnectorType.MYSQL, Long.toString(connection),
                Map.of("sql", "SELECT name FROM customer WHERE id = ${id}", "single", true), object("id", Map.of("type", "integer")), output(), null);
        long id = Long.parseLong(operations.save(null, draft)); var contract = operations.publish(id, 1);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ? AND table_name = 'customer'", Integer.class, SCHEMA));
        var input = mock(ReadOnlyContext.class); when(input.get("input")).thenReturn(Map.of("id", 1)); var resources = new ExecutionResources();
        assertEquals(Map.of("data", Map.of("name", "original")), run(contract, input, resources));
        long policyId = Long.parseLong(operations.save(null, staticOperation("customerPolicy", Map.of("name", "eligible"))));
        var policy = operations.publish(policyId, 1);
        var flow = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", EMPTY, "outputSchema", object("data", object("name", Map.of("type", "string"))),
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "sql", "kind", "DATA", "operationCode", contract.code(), "operationVersion", 1, "inputs", Map.of("id", Map.of("kind", "CONSTANT", "value", 1))),
                Map.of("id", "policy", "kind", "DATA", "operationCode", policy.code(), "operationVersion", 1), Map.of("id", "end", "kind", "END", "inputs", Map.of("data", Map.of("kind", "NODE", "nodeId", "sql", "path", List.of("data"))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "sql"), Map.of("id", "b", "source", "sql", "target", "policy"), Map.of("id", "c", "source", "policy", "target", "end"))), FlowDocument.class);
        long flowId = Long.parseLong(flows.create(new FlowModels.SaveRequest("多源数据流程", null, flow))); var valid = flows.validate(flowId, 1); assertTrue(valid.success(), valid.diagnostics().toString());
        var ir = IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, flowId, valid.version()));
        var execution = new TreeChainRuntime(compiler, registry).execute(compiler.compile(ir), Map.of(), ExecutionOptions.defaults());
        assertEquals(ExecutionStatus.SUCCEEDED, execution.status(), String.valueOf(execution.error()));
        assertEquals(List.of(Map.of("kind", "CONNECTION", "id", Long.toString(connection), "revision", 1L)), execution.trace().getLast().details().get("resourceRevisions"));
        connections.save(connection, mysql(ROTATED, 1L));
        assertEquals(Map.of("data", Map.of("name", "original")), run(contract, input, resources));
        assertEquals(Map.of("data", Map.of("name", "rotated")), run(contract, input, new ExecutionResources()));
        var preview = operations.preview(id, new PreviewRequest(Map.of("id", 1), true, null)); assertTrue(preview.success(), preview.message()); assertEquals(2L, preview.connectionRevision());
        assertThrows(RuntimeException.class, () -> operations.save(null, new OperationRequest("invalidWrite", "非法写入", "", ConnectorType.MYSQL, Long.toString(connection), Map.of("sql", "DELETE FROM customer"), EMPTY, output(), null)));
    }
    @Test void credentialRotationRetainsOmittedSecretsAndPublicContractsNeverRevealPrivateDefinitions() throws Exception {
        long connection = Long.parseLong(connections.save(null, new ConnectionRequest("客户 API", ConnectorType.HTTP, "test",
                Map.of("baseUrl", "https://example.com", "headers", Map.of("Authorization", "Bearer secret-value")), null, true)));
        assertFalse(json.writeValueAsString(connections.get(connection)).contains("secret-value"));
        String encrypted = jdbc.queryForObject("SELECT config_cipher FROM yc_connection WHERE id = ?", String.class, connection); assertFalse(encrypted.contains("secret-value"));
        connections.save(connection, new ConnectionRequest("客户 API", ConnectorType.HTTP, "test", Map.of("baseUrl", "https://example.com"), 1L, true));
        assertTrue(connections.get(connection).hasCredentials());
        var request = new OperationRequest("httpCustomer", "客户资料", "客户公开说明", ConnectorType.HTTP, Long.toString(connection),
                Map.of("path", "/private/customer/${id}", "method", "GET"), object("id", Map.of("type", "string")), output(), null);
        long operation = Long.parseLong(operations.save(null, request)); operations.publish(operation, 1);
        for (String permission : List.of("datasource:read", "datasource:use")) jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, 'OPERATION', ?, ?)", Long.toString(operation), permission);
        var consumer = new LoginUser(); consumer.setTenantId(1L); consumer.setUserId(9962L); consumer.setUserName("data-consumer"); consumer.setPermissions(Set.of("datasource:read", "datasource:use", "component:use")); SecurityContext.set(consumer);
        String publicJson = json.writeValueAsString(operations.contract("httpCustomer", 1));
        assertFalse(publicJson.contains("private/customer")); assertFalse(publicJson.contains("connectionId")); assertFalse(publicJson.contains("secret-value"));
        assertEquals(403, assertThrows(BizException.class, () -> operations.draft(operation)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> connections.get(connection)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> operations.preview(operation, new PreviewRequest(Map.of(), false, null))).getCode());
        jdbc.update("DELETE FROM yc_resource_grant WHERE resource_type = 'OPERATION' AND resource_id = ?", Long.toString(operation));
        assertEquals(403, assertThrows(BizException.class, () -> operations.contract("httpCustomer", 1)).getCode());
    }
    @Test void previewIsBoundedMasksDeclaredFieldsAndDoesNotCallExternalSystemsByDefault() {
        var schema = object("data", Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string", "x-sensitive", true), "password", Map.of("type", "string"))));
        long id = Long.parseLong(operations.save(null, new OperationRequest("privateSample", "样例", "", ConnectorType.STATIC, null,
                Map.of("data", Map.of("name", "private-name", "password", "secret-value")), EMPTY, schema, null)));
        var result = operations.preview(id, new PreviewRequest(Map.of(), false, null)); assertTrue(result.success());
        assertFalse(result.output().toString().contains("private-name")); assertFalse(result.output().toString().contains("secret-value"));
        new com.yicore.runtime.contract.FieldSchema(result.inferredSchema());
        assertFalse(operations.preview(id, new PreviewRequest(Map.of(), false, Collections.nCopies(1001, "large"))).success());
        var connection = connections.save(null, new ConnectionRequest("不可达 API", ConnectorType.HTTP, "test", Map.of("baseUrl", "http://127.0.0.1:1"), null, true));
        long mockId = Long.parseLong(operations.save(null, new OperationRequest("sampleHttp", "样例 API", "", ConnectorType.HTTP, connection, Map.of("path", "/"), EMPTY, output(), null)));
        assertTrue(operations.preview(mockId, new PreviewRequest(Map.of(), false, Map.of("name", "mock"))).success());
        assertFalse(operations.preview(mockId, new PreviewRequest(Map.of(), true, null)).success());
    }
    private Object run(OperationContract operation, ReadOnlyContext input, ExecutionResources resources) {
        return ((ValueResult) component.execute(new ComponentRequest("data", input, mock(MutableContext.class),
                Map.of("operationCode", operation.code(), "operationVersion", operation.version(), "definitionHash", operation.definitionHash(), "source", "input"),
                mock(CancellationToken.class), Deadline.after(Duration.ofSeconds(5), Clock.systemUTC()), "execution", 1, resources, NodeDataCapture.disabled()))).value();
    }
    private static OperationRequest staticOperation(String code, Object data) { return new OperationRequest(code, "静态数据", "", ConnectorType.STATIC, null, Map.of("data", data), EMPTY, output(), null); }
    private static Map<String, Object> output() { return object("data", object("name", Map.of("type", "string"))); }
    private static Map<String, Object> object(String name, Map<String, Object> field) { return Map.of("type", "object", "properties", Map.of(name, field), "required", List.of(name)); }
    private static ConnectionRequest mysql(String schema, Long revision) {
        var uri = java.net.URI.create(URL.substring("jdbc:".length()));
        return new ConnectionRequest("独立客户库", ConnectorType.MYSQL, "test", Map.of("host", uri.getHost(), "port", uri.getPort(), "database", schema, "username", USER, "password", PASSWORD, "sslMode", "DISABLED"), revision, true);
    }
    private FlowDocument dataFlow(OperationContract operation) {
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", EMPTY, "outputSchema", object("name", Map.of("type", "string")), "nodes",
                List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "query", "kind", "DATA", "operationCode", operation.code(), "operationVersion", operation.version()),
                Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", "query", "path", List.of("data", "name"))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "query"), Map.of("id", "b", "source", "query", "target", "end"))), FlowDocument.class);
    }
}
