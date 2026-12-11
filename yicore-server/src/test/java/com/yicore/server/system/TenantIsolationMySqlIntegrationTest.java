/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.flow.*;
import com.yicore.engine.security.*;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.server.security.AdminTokenValidator;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.yicore.server.system.SystemModels.*;
import static com.yicore.engine.security.ResourceAccessService.Type.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TenantIsolationMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33309/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yc_tenants_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> URL + SCHEMA + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
        r.add("spring.datasource.hikari.connection-timeout", () -> "1000");
        r.add("yicore.security.jwt-secret", () -> "tenant-integration-secret-01234567890123456789"); r.add("yicore.security.bootstrap-token", () -> "tenant-integration-bootstrap-0123456789");
        r.add("yicore.runtime.enabled", () -> "false"); r.add("yicore.redis.enabled", () -> "false");
        r.add("yicore.runtime.worker-jar", () -> java.nio.file.Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + SCHEMA);
    }
    @AfterAll static void cleanup() { new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD)).execute("DROP DATABASE IF EXISTS " + SCHEMA); }
    @AfterEach void clear() { SecurityContext.clear(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired TenantManagementService tenants;
    @Autowired UserManagementService users;
    @Autowired FlowDraftService flows;
    @Autowired FlowDeploymentService deployments;
    @Autowired FlowExtractionService extraction;
    @Autowired AdminTokenValidator identities;
    @Autowired ResourceAccessService resources;
    @Autowired ExecutionAdmission admission;
    @Autowired TenantExecutionLeases leases;
    @Autowired YcExecLogMapper logs;
    @Autowired com.yicore.engine.dataaccess.DataOperationService operations;
    @Autowired com.yicore.runtime.compile.RuntimeCompiler compiler;
    @Autowired com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    @Autowired com.yicore.engine.component.BusinessComponentService components;
    @Autowired ResourceGrantManagementService grants;

    @Test void componentRulesRemainPrivateAndMoveWithTheirComponent() throws Exception {
        jdbc.update("INSERT INTO yc_user(id, username, password_hash, must_change_password) VALUES (180, 'component-platform-test', 'unused', 0)");
        jdbc.update("INSERT INTO yc_user_role VALUES (180, 1)");
        var platform = actor(180); SecurityContext.set(platform);
        long a = tenant("COMPONENT_A"), b = tenant("COMPONENT_B");
        long userA = user("component-a-admin", a), userB = user("component-b-admin", b);
        SecurityContext.set(actor(userA));
        var document = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                 "nodes":[{"id":"start","kind":"START"},{"id":"end","kind":"END"}],
                 "edges":[{"id":"a","source":"start","target":"end"}]}
                """, FlowDocument.class);
        long id = Long.parseLong(components.save(null, new com.yicore.engine.component.BusinessComponentModels.DraftRequest("tenant-component", "租户内部规则", "", "", document, null)));
        var valid = components.validate(id, 1); assertTrue(valid.success(), valid.diagnostics().toString());
        components.publish(id, new com.yicore.engine.component.BusinessComponentModels.PublishRequest(1, valid.compiledHash()));
        SecurityContext.set(actor(userB));
        assertEquals(403, assertThrows(BizException.class, () -> components.draft(id)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> components.validate(id, 2)).getCode());
        SecurityContext.set(platform);
        assertTrue(tenants.resources(FLOW, null, "租户内部规则", 1).getList().isEmpty());
        assertTrue(grants.candidates(FLOW, "租户内部规则", 1, null).getList().isEmpty());
        assertEquals(403, assertThrows(BizException.class, () -> flows.get(id)).getCode());
        assertEquals(400, assertThrows(BizException.class, () -> tenants.assign(FLOW, id, new TenantManagementService.Assignment(b, a))).getCode());
        try (var lease = leases.acquire(a)) {
            assertEquals(400, assertThrows(BizException.class, () -> tenants.assign(COMPONENT, id, new TenantManagementService.Assignment(b, a))).getCode());
        }
        tenants.assign(COMPONENT, id, new TenantManagementService.Assignment(b, a));
        assertEquals(b, resources.tenantId(COMPONENT, id));
        assertEquals(b, resources.tenantId(FLOW, id));
        assertEquals(b, jdbc.queryForObject("SELECT tenant_id FROM yc_chain_draft WHERE id = ?", Long.class, id));
        SecurityContext.set(actor(userA));
        assertEquals(403, assertThrows(BizException.class, () -> components.draft(id)).getCode());
        SecurityContext.set(actor(userB));
        assertEquals(1, components.draft(id).publishedVersion());
        assertTrue(components.validate(id, 2).success());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE resource_id = ? AND resource_type = 'FLOW'", Integer.class, Long.toString(id)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE resource_id = ? AND action_code = 'component:publish' AND tenant_id = ?", Integer.class, Long.toString(id), a));
    }

    @Test void executionCapacityReservesConnectionsAndRecoversAfterFailureAndClose() {
        assertEquals(403, assertThrows(BizException.class, () -> leases.acquire(Long.MAX_VALUE)).getCode());
        try (var first = leases.acquire(1L); var second = leases.acquire(1L)) {
            assertEquals(503, assertThrows(BizException.class, () -> leases.acquire(1L)).getCode());
            // These operations need another connection while both execution slots are held.
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_tenant WHERE id = 1", Integer.class));
            assertEquals(0, jdbc.update("UPDATE yc_user SET token_version = token_version + 1 WHERE id = -1"));
        }
        try (var first = leases.acquire(1L); var second = leases.acquire(1L)) {
            assertEquals(503, assertThrows(BizException.class, () -> leases.acquire(1L)).getCode());
        }
    }

    @Test void transactionOwnsTheLeaseUntilCompletion() {
        var transactions = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        transactions.executeWithoutResult(status -> {
            try (var first = leases.acquire(1L); var second = leases.acquire(1L)) { }
            assertEquals(503, assertThrows(BizException.class, () -> leases.acquire(1L)).getCode());
        });
        try (var first = leases.acquire(1L); var second = leases.acquire(1L)) {
            assertEquals(1, jdbc.queryForObject("SELECT 1", Integer.class));
        }
    }

    @Test void ownershipTransferFencesExecutionsClearsGrantsAndKeepsHistoricalTenant() throws Exception {
        jdbc.update("INSERT INTO yc_user(id, username, password_hash, must_change_password) VALUES (100, 'platform-tenant-test', 'unused', 0)");
        jdbc.update("INSERT INTO yc_user_role VALUES (100, 1)");
        var platform = actor(100); SecurityContext.set(platform);
        long a = tenant("TENANT_A"), b = tenant("TENANT_B");
        long userA = user("tenant-a-admin", a), userB = user("tenant-b-admin", b);
        SecurityContext.set(actor(userA));
        var document = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                 "nodes":[{"id":"start","kind":"START"},{"id":"end","kind":"END"}],
                 "edges":[{"id":"a","source":"start","target":"end"}]}
                """, FlowDocument.class);
        long id = Long.parseLong(flows.create(new FlowModels.SaveRequest("租户流程", null, document)));
        var validation = flows.validate(id, 1); assertTrue(validation.success(), validation.diagnostics().toString());
        flows.publish(id, new FlowModels.PublishRequest(validation.revision(), validation.documentHash(), validation.version(), validation.compiledHash()));
        String packageHash = deployments.deployments(id).getFirst().packageHash();
        deployments.promote(id, new FlowDeploymentService.PromotionRequest("development", "test", packageHash, 0));
        deployments.promote(id, new FlowDeploymentService.PromotionRequest("test", "production", packageHash, 0));
        String code = flows.get(id).code();
        jdbc.update("INSERT INTO yc_exec_log(id, trace_id, chain_name, tenant_id, start_time, end_time, success, duration_ms, trace_status) VALUES (101, 'tenant-old-trace', ?, ?, NOW(), NOW(), 1, 1, 'COMPLETE')", code, a);
        SecurityContext.set(actor(userB));
        assertEquals(0, flows.list("", 1).getTotal());
        assertEquals(403, assertThrows(BizException.class, () -> flows.get(id)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> tenants.assign(FLOW, id, new TenantManagementService.Assignment(b, a))).getCode());
        SecurityContext.set(platform);
        try (var lease = admission.holdTenant(code)) {
            assertEquals(400, assertThrows(BizException.class, () -> tenants.assign(FLOW, id, new TenantManagementService.Assignment(b, a))).getCode());
            assertEquals(a, resources.tenantId(FLOW, id));
        }
        tenants.assign(FLOW, id, new TenantManagementService.Assignment(b, a));
        assertEquals(b, jdbc.queryForObject("SELECT tenant_id FROM yc_chain WHERE id = ?", Long.class, id));
        assertEquals(a, jdbc.queryForObject("SELECT tenant_id FROM yc_exec_log WHERE id = 101", Long.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM yc_resource_owner WHERE resource_type = 'FLOW' AND resource_id = ?", Integer.class, Long.toString(id)));
        SecurityContext.set(actor(userA));
        assertEquals(0, flows.list("", 1).getTotal());
        assertEquals(403, assertThrows(BizException.class, () -> admission.require(code, null)).getCode());
        SecurityContext.set(actor(userB));
        assertEquals(1, flows.list("", 1).getTotal());
        assertEquals(403, assertThrows(BizException.class, () -> resources.requireExecution(101L, "trace:read")).getCode());
        assertEquals(0, logs.selectTraceSummary(new YcTraceSummaryQueryDTO(), 3000, resources.queryScope(FLOW, "trace:read")).getTotalCount());
        SecurityContext.set(platform);
        assertEquals(1, logs.selectTraceSummary(new YcTraceSummaryQueryDTO(), 3000, resources.queryScope(FLOW, "trace:read")).getTotalCount());
        SecurityContext.set(actor(userA));
        var empty = Map.<String, Object>of("type", "object");
        var output = Map.<String, Object>of("type", "object", "properties", Map.of("data", Map.of("type", "string")), "required", List.of("data"));
        long operation = Long.parseLong(operations.save(null, new com.yicore.engine.dataaccess.DataAccessModels.OperationRequest(
                "tenant_data", "租户数据", "", com.yicore.engine.dataaccess.DataAccessModels.ConnectorType.STATIC, null, Map.of("data", "private"), empty, output, null)));
        operations.publish(operation, 1);
        var dataFlow = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", empty, "outputSchema", output,
                "nodes", List.of(Map.of("id", "s", "kind", "START"), Map.of("id", "d", "kind", "DATA", "operationCode", "tenant_data", "operationVersion", 1),
                    Map.of("id", "e", "kind", "END", "inputs", Map.of("data", Map.of("kind", "NODE", "nodeId", "d", "path", List.of("data"))))),
                "edges", List.of(Map.of("id", "a", "source", "s", "target", "d"), Map.of("id", "b", "source", "d", "target", "e"))), FlowDocument.class);
        long dependent = Long.parseLong(flows.create(new FlowModels.SaveRequest("租户数据依赖", null, dataFlow)));
        var checked = flows.validate(dependent, 1); assertTrue(checked.success(), checked.diagnostics().toString());
        flows.publish(dependent, new FlowModels.PublishRequest(checked.revision(), checked.documentHash(), checked.version(), checked.compiledHash()));
        var compiled = compiler.compile(com.yicore.runtime.ir.IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain WHERE id = ?", String.class, dependent)));
        releases.requireExecutable(compiled);
        SecurityContext.set(platform);
        var source = flows.get(dependent);
        var extracted = extraction.extract(dependent, new FlowExtractionService.Request(source.revision(), source.documentHash(),
                Set.of("d"), Map.of(), Map.of(), "tenant_data_component", "租户数据组件", "", ""));
        assertEquals(a, resources.tenantId(COMPONENT, extracted.componentId()));
        assertEquals(a, resources.tenantId(FLOW, jdbc.queryForObject("SELECT implementation_chain_id FROM yc_component WHERE id = ?", Long.class, extracted.componentId())));
        assertTrue(flows.validate(dependent, extracted.revision()).success());
        tenants.assign(OPERATION, operation, new TenantManagementService.Assignment(b, a));
        assertEquals(403, assertThrows(BizException.class, () -> releases.requireExecutable(compiled)).getCode());
        SecurityContext.set(actor(userA));
        assertEquals(403, assertThrows(BizException.class, () -> operations.contract("tenant_data", 1)).getCode());
        SecurityContext.set(actor(userB));
        assertEquals(1, operations.catalog("", 1).getTotal());
        SecurityContext.set(platform);
        tenants.save(b, new TenantManagementService.Save("TENANT_B", "TENANT_B", "", false, 1));
        assertEquals(403, assertThrows(BizException.class, () -> admission.flowTenant(code)).getCode());
    }

    private long tenant(String code) { return Long.parseLong(tenants.save(null, new TenantManagementService.Save(code, code, "", true, null))); }
    private long user(String name, long tenant) {
        long role = jdbc.queryForObject("SELECT id FROM yc_role WHERE tenant_id = ? AND role_code = 'TENANT_ADMIN'", Long.class, tenant);
        long id = Long.parseLong(users.create(new UserRequest(name, name, true, "Tenant-Tests!2026", Set.of(role), null, tenant)));
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = ?", id); return id;
    }
    private LoginUser actor(long id) {
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(id); user.setUserName(jdbc.queryForObject("SELECT username FROM yc_user WHERE id = ?", String.class, id));
        user.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = ?", Long.class, id)); identities.validate(user); return user;
    }
}
