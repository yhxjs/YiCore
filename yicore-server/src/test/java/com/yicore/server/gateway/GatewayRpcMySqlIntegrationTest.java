/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.api.action.*;
import com.yicore.api.gateway.GatewaySignatures;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.common.security.*;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.engine.gateway.GatewayService;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.runtime.action.ActionTriggerProcessor;
import com.yicore.engine.runtime.normalize.ActionTriggerConfig;
import com.yicore.engine.runtime.support.*;
import com.yicore.engine.security.TenantExecutionLeases;
import com.yicore.gateway.GatewayClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import static com.yicore.api.gateway.GatewayProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GatewayRpcMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yc_gateway_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> URL + SCHEMA + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION innodb_lock_wait_timeout = 2");
        r.add("yicore.security.jwt-secret", () -> "gateway-integration-secret-01234567890123456789");
        r.add("yicore.security.bootstrap-token", () -> "gateway-integration-bootstrap-0123456789");
        r.add("yicore.interaction.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("yicore.runtime.enabled", () -> "true");
        r.add("yicore.runtime.worker-jar", () -> Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + SCHEMA);
    }
    @AfterAll static void cleanup() { new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD)).execute("DROP DATABASE " + SCHEMA); }
    @LocalServerPort int port;
    @Autowired GatewayService gateways;
    @Autowired ActionRegistry actions;
    @Autowired ActionTriggerProcessor processor;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired InteractionMasterKeyCipher cipher;
    @Autowired TenantExecutionLeases tenantLeases;
    @Autowired com.yicore.engine.flow.FlowDraftService flows;
    @Autowired com.yicore.engine.flow.FlowDeploymentService deployments;
    @Autowired com.yicore.engine.component.BusinessComponentService components;
    @Autowired com.yicore.engine.execute.PublishedChainExecutionFacade executions;
    @Autowired com.yicore.server.system.TenantManagementService tenants;
    @Autowired com.yicore.server.security.AdminTokenValidator identities;
    @Autowired com.yicore.server.security.JwtService jwt;
    private static final java.util.concurrent.atomic.AtomicInteger INVOCATIONS = new java.util.concurrent.atomic.AtomicInteger();
    private final List<GatewayClient> clients = new ArrayList<>();
    private HttpClient http;
    @BeforeEach void setup() {
        org.slf4j.MDC.clear();
        INVOCATIONS.set(0);
        jdbc.update("DELETE FROM yc_gateway_instance"); jdbc.update("DELETE FROM yc_gateway_provider"); jdbc.update("DELETE FROM yc_gateway_nonce");
        jdbc.update("INSERT IGNORE INTO yc_user(id, username, password_hash) VALUES (9988, 'gateway-test', 'unused')");
        LoginUser user = new LoginUser(); user.setUserId(9988L); user.setTenantId(1L); user.setUserName("gateway-test"); user.setPermissions(Set.of("interaction:read", "interaction:manage", "component:read")); SecurityContext.set(user);
        http = HttpClient.newHttpClient();
    }
    @AfterEach void close() { clients.forEach(GatewayClient::close); SecurityContext.clear(); org.slf4j.MDC.clear(); http.shutdownNow(); }

    @Test void twoIndependentApplicationsRegisterAndReceiveRoutedHttpCalls() throws Exception {
        var credential = gateways.create(form(true));
        int firstPort = freePort();
        var first = start(credential, firstPort, "a");
        awaitRegistered(first);
        assertEquals(1, gateways.list(1, 10).getList().getFirst().instances().size());
        var second = start(credential, freePort(), "b");
        awaitRegistered(second);
        var provider = gateways.list(1, 10).getList().getFirst();
        assertEquals(2, provider.instances().stream().filter(GatewayService.Instance::online).count());
        assertTrue(provider.instances().stream().allMatch(i -> i.ip().equals("127.0.0.1")));
        assertEquals("echo", actions.listSubjects().iterator().next().getActions().get("echo").getCode());
        for (String expected : List.of("a", "b", "a", "b")) assertEquals(expected, invoke(GatewayService.RouteStrategy.ROUND_ROBIN).get("instance"));
        assertEquals("a", invoke(GatewayService.RouteStrategy.FIRST).get("instance"));
        assertEquals("b", invoke(GatewayService.RouteStrategy.LAST).get("instance"));
        String nonce = UUID.randomUUID().toString(), timestamp = Long.toString(System.currentTimeMillis());
        byte[] rpcBody = json.writeValueAsBytes(new Request(VERSION, nonce, "INVOKE", "demo_rpc", "a", Map.of("actionCode", "echo", "actionContractHash", GatewayActionContract.hash(gateways.byCode("demo_rpc").actions().getFirst()), "params", Map.of("message", "once"))));
        var invocation = HttpRequest.newBuilder(URI.create(endpoint(firstPort))).header("Content-Type", "application/json")
                .header(KEY, credential.accessKey()).header(TIME, timestamp).header(NONCE, nonce)
                .header(SIGNATURE, GatewaySignatures.sign(credential.secret(), "REQUEST", credential.accessKey(), timestamp, nonce, rpcBody))
                .POST(HttpRequest.BodyPublishers.ofByteArray(rpcBody)).build();
        assertEquals(200, http.send(invocation, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, http.send(invocation, HttpResponse.BodyHandlers.ofString()).statusCode());
        for (int i = 0; i < 12; i++) assertTrue(Set.of("a", "b").contains(invoke(GatewayService.RouteStrategy.RANDOM).get("instance")));
        first.close();
        assertEquals("b", invoke(GatewayService.RouteStrategy.FIRST).get("instance"));
        second.close();
        assertThrows(com.yicore.engine.runtime.error.ActionExecutionFailure.class, () -> invoke(GatewayService.RouteStrategy.ROUND_ROBIN));
    }

    @Test void gatewayActionsCanRunWhileTenantExecutionLeaseIsHeld() throws Exception {
        var credential = gateways.create(form(true));
        var client = start(credential, freePort(), "a");
        awaitRegistered(client);
        try (var lease = tenantLeases.acquire(1L)) {
            for (var strategy : GatewayService.RouteStrategy.values()) {
                assertEquals("a", invoke(strategy).get("instance"));
            }
        }
    }

    @Test void movingPublishedFlowRejectsForeignGatewayBeforeDebugAndBackgroundExecution() throws Exception {
        var platform = SecurityContext.get(); platform.setSuperAdmin(true);
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = 9988");
        jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9988, 1)");
        platform.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = 9988", Long.class));
        identities.validate(platform);
        var credential = gateways.create(form(true));
        awaitRegistered(start(credential, freePort(), "a"));
        var document = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                 "nodes":[{"id":"s","kind":"START"},
                   {"id":"a","kind":"ATOMIC","capability":"actionTrigger",
                    "config":{"subjectCode":"demo_rpc","actionCode":"echo","failOnError":true},
                    "inputSchema":{"type":"object","properties":{"message":{"type":"string"}},"required":["message"]},
                    "outputSchema":{"type":"object","properties":{"result":{"type":"object"}}},
                    "inputs":{"message":{"kind":"CONSTANT","value":"tenant-boundary"}}},
                   {"id":"e","kind":"END"}],
                 "edges":[{"id":"sa","source":"s","target":"a"},{"id":"ae","source":"a","target":"e"}]}
                """, com.yicore.engine.flow.FlowDocument.class);
        long component = Long.parseLong(components.save(null, new com.yicore.engine.component.BusinessComponentModels.DraftRequest(
                "gateway_migration", "网关执行规则", "", "", document, null)));
        var componentValidation = components.validate(component, 1);
        assertTrue(componentValidation.success(), componentValidation.diagnostics().toString());
        components.publish(component, new com.yicore.engine.component.BusinessComponentModels.PublishRequest(1, componentValidation.compiledHash()));
        var flow = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                 "nodes":[{"id":"s","kind":"START"},
                   {"id":"a","kind":"COMPONENT","componentCode":"gateway_migration","componentVersion":1},
                   {"id":"e","kind":"END"}],
                 "edges":[{"id":"sa","source":"s","target":"a"},{"id":"ae","source":"a","target":"e"}]}
                """, com.yicore.engine.flow.FlowDocument.class);
        long id = Long.parseLong(flows.create(new com.yicore.engine.flow.FlowModels.SaveRequest("网关租户隔离", null, flow)));
        var validation = flows.validate(id, 1);
        assertTrue(validation.success(), validation.diagnostics().toString());
        flows.publish(id, new com.yicore.engine.flow.FlowModels.PublishRequest(validation.revision(), validation.documentHash(), validation.version(), validation.compiledHash()));
        promoteToProduction(id);
        String code = flows.get(id).code();
        assertTrue(executions.execute(code, Map.of(), null).success());
        assertEquals(1, INVOCATIONS.get());

        long target = Long.parseLong(tenants.save(null, new com.yicore.server.system.TenantManagementService.Save("GATEWAY_TARGET", "目标租户", "", true, null)));
        tenants.assign(com.yicore.engine.security.ResourceAccessService.Type.FLOW, id,
                new com.yicore.server.system.TenantManagementService.Assignment(target, 1L));
        tenants.assign(com.yicore.engine.security.ResourceAccessService.Type.COMPONENT, component,
                new com.yicore.server.system.TenantManagementService.Assignment(target, 1L));
        assertGatewayTenantRejected(() -> executions.execute(code, Map.of(), null));
        jdbc.update("INSERT INTO yc_interaction_consumer(id, tenant_id, consumer_code, consumer_name, crypto_suite, callback_origin, consumer_public_key, consumer_key_fingerprint) VALUES (9989, ?, 'gateway-migration-consumer', '迁移测试使用方', 'RSA_AES', 'https://example.test', 'unused', ?)", target, "a".repeat(64));
        jdbc.update("INSERT INTO yc_consumer_flow_grant(consumer_id, chain_id, granted_by) VALUES (9989, ?, 9988)", id);
        var job = com.yicore.engine.domain.dto.YcExecuteOptions.builder().executeMode("job").executionUserId(9988L).build();
        var webhook = com.yicore.engine.domain.dto.YcExecuteOptions.builder().executeMode("webhook")
                .consumerCode("gateway-migration-consumer").executionTenantId(target).build();
        SecurityContext.clear();
        assertGatewayTenantRejected(() -> executions.execute(code, Map.of(), job));
        assertGatewayTenantRejected(() -> executions.execute(code, Map.of(), webhook));
        assertEquals(1, INVOCATIONS.get(), "Rejected executions must not reach the business gateway");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM yc_exec_log WHERE chain_name = ?", Integer.class, code));

        SecurityContext.set(platform);
        tenants.assign(com.yicore.engine.security.ResourceAccessService.Type.FLOW, id,
                new com.yicore.server.system.TenantManagementService.Assignment(1L, target));
        tenants.assign(com.yicore.engine.security.ResourceAccessService.Type.COMPONENT, component,
                new com.yicore.server.system.TenantManagementService.Assignment(1L, target));
        SecurityContext.clear();
        assertTrue(executions.execute(code, Map.of(), job).success());
        assertEquals(2, INVOCATIONS.get());
    }

    @Test void fixedComponentRejectsReregisteredContractUntilNewVersionIsPublished() throws Exception {
        var user = SecurityContext.get(); user.setSuperAdmin(true);
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = 9988");
        jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9988, 1)");
        user.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = 9988", Long.class));
        identities.validate(user);
        var credential = gateways.create(form(true));
        var original = start(credential, freePort(), "a"); awaitRegistered(original);
        var document = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                 "nodes":[{"id":"s","kind":"START"},
                   {"id":"a","kind":"ATOMIC","capability":"actionTrigger",
                    "config":{"subjectCode":"demo_rpc","actionCode":"echo","failOnError":false},
                    "inputSchema":{"type":"object","properties":{"message":{"type":"string"}},"required":["message"]},
                    "outputSchema":{"type":"object","properties":{"result":{"type":"object"}}},
                    "inputs":{"message":{"kind":"CONSTANT","value":"contract-boundary"}}},
                   {"id":"e","kind":"END"}],
                 "edges":[{"id":"sa","source":"s","target":"a"},{"id":"ae","source":"a","target":"e"}]}
                """, com.yicore.engine.flow.FlowDocument.class);
        long component = Long.parseLong(components.save(null, new com.yicore.engine.component.BusinessComponentModels.DraftRequest(
                "gateway_contract", "网关契约规则", "", "", document, null)));
        var validation = components.validate(component, 1);
        assertTrue(validation.success(), validation.diagnostics().toString());
        var publication = components.publish(component, new com.yicore.engine.component.BusinessComponentModels.PublishRequest(1, validation.compiledHash()));
        var flow = json.readValue("""
                {"documentVersion":"2.0","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                 "nodes":[{"id":"s","kind":"START"},{"id":"a","kind":"COMPONENT","componentCode":"gateway_contract","componentVersion":1},{"id":"e","kind":"END"}],
                 "edges":[{"id":"sa","source":"s","target":"a"},{"id":"ae","source":"a","target":"e"}]}
                """, com.yicore.engine.flow.FlowDocument.class);
        long id = Long.parseLong(flows.create(new com.yicore.engine.flow.FlowModels.SaveRequest("网关动作契约", null, flow)));
        var published = flows.validate(id, 1);
        assertTrue(published.success(), published.diagnostics().toString());
        flows.publish(id, new com.yicore.engine.flow.FlowModels.PublishRequest(published.revision(), published.documentHash(), published.version(), published.compiledHash()));
        promoteToProduction(id);
        String code = flows.get(id).code();
        assertTrue(executions.execute(code, Map.of(), null).success());
        String manifest = jdbc.queryForObject("SELECT dependencies_json FROM yc_component_version WHERE component_id = ? AND version_no = 1", String.class, component);
        assertTrue(manifest.contains("GATEWAY_ACTION"));
        original.close();
        int port = freePort();
        var replacement = new GatewayClient(new GatewayClient.Config(platform(), "demo_rpc", "b", endpoint(port), "127.0.0.1", port,
                credential.accessKey(), credential.secret(), GatewayClient.Config.DEFAULT_NONCE_CAPACITY), new ChangedEcho());
        clients.add(replacement); replacement.start(); awaitRegistered(replacement);
        assertEquals(409, assertThrows(com.yicore.common.exception.BizException.class,
                () -> executions.execute(code, Map.of(), null)).getCode());
        assertEquals(1, INVOCATIONS.get(), "failOnError=false must not hide a contract change or invoke the new action");
        assertEquals(manifest, jdbc.queryForObject("SELECT dependencies_json FROM yc_component_version WHERE component_id = ? AND version_no = 1", String.class, component));
        var nextValidation = components.validate(component, publication.revision());
        assertTrue(nextValidation.success(), nextValidation.diagnostics().toString());
        assertNotEquals(validation.compiledHash(), nextValidation.compiledHash());
        components.publish(component, new com.yicore.engine.component.BusinessComponentModels.PublishRequest(publication.revision(), nextValidation.compiledHash()));
        com.fasterxml.jackson.databind.node.ObjectNode nextFlow = json.valueToTree(flow);
        ((com.fasterxml.jackson.databind.node.ObjectNode) nextFlow.path("nodes").get(1)).put("componentVersion", 2);
        long nextId = Long.parseLong(flows.create(new com.yicore.engine.flow.FlowModels.SaveRequest("网关动作新版本", null,
                json.treeToValue(nextFlow, com.yicore.engine.flow.FlowDocument.class))));
        var next = flows.validate(nextId, 1);
        assertTrue(next.success(), next.diagnostics().toString());
        flows.publish(nextId, new com.yicore.engine.flow.FlowModels.PublishRequest(next.revision(), next.documentHash(), next.version(), next.compiledHash()));
        promoteToProduction(nextId);
        assertTrue(executions.execute(flows.get(nextId).code(), Map.of(), null).success());
        assertEquals(2, INVOCATIONS.get());
        assertEquals(409, assertThrows(com.yicore.common.exception.BizException.class,
                () -> executions.execute(code, Map.of(), null)).getCode());
    }

    private void promoteToProduction(long id) {
        String packageHash = deployments.deployments(id).getFirst().packageHash();
        deployments.promote(id, new com.yicore.engine.flow.FlowDeploymentService.PromotionRequest("development", "test", packageHash, 0));
        deployments.promote(id, new com.yicore.engine.flow.FlowDeploymentService.PromotionRequest("test", "production", packageHash, 0));
    }

    private static void assertGatewayTenantRejected(org.junit.jupiter.api.function.Executable execute) {
        var failure = assertThrows(com.yicore.common.exception.BizException.class, execute);
        assertEquals(403, failure.getCode());
        assertTrue(failure.getMessage().contains("网关"), failure.getMessage());
    }

    @Test void explicitlyBlankParameterTypesAreRejectedWithoutSdkDefaulting() throws Exception {
        var credential = gateways.create(form(true));
        for (Object invalid : List.of(new EmptyParameterType(), new BlankParameterType())) {
            try (var client = new GatewayClient(new GatewayClient.Config(platform(), "demo_rpc", "a", endpoint(19999),
                    "127.0.0.1", 19999, credential.accessKey(), credential.secret(), GatewayClient.Config.DEFAULT_NONCE_CAPACITY), invalid)) {
                var response = rpc(credential, "REGISTER", "demo_rpc", Map.of("endpoint", endpoint(19999), "actions", client.actions()));
                assertEquals(400, response.statusCode(), response.body());
                assertTrue(gateways.list(1, 10).getList().getFirst().instances().isEmpty());
                assertTrue(gateways.byCode("demo_rpc").actions().isEmpty());
            }
        }
    }

    @Test void gatewayRegistrationAndHeartbeatCanRunWhileTenantExecutionLeaseIsHeld() throws Exception {
        var credential = gateways.create(form(true));
        try (var lease = tenantLeases.acquire(1L)) {
            assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
            assertEquals(200, rpc(credential, "HEARTBEAT", "demo_rpc", Map.of()).statusCode());
            assertTrue(gateways.list(1, 10).getList().getFirst().instances().getFirst().online());
        }
    }

    @Test void signaturesGatewayBindingAndReplayAreEnforcedWithReportedEndpoints() throws Exception {
        var credential = gateways.create(form(true));
        var payload = registration(endpoint(19999));
        String id = UUID.randomUUID().toString();
        byte[] body = json.writeValueAsBytes(new Request(VERSION, id, "REGISTER", "demo_rpc", "a", payload));
        assertEquals(401, send(credential.accessKey(), Base64.getUrlEncoder().encodeToString(new byte[32]), id, body).statusCode());
        assertEquals(0, gateways.list(1, 10).getList().getFirst().instances().size());
        var success = send(credential.accessKey(), credential.secret(), id, body);
        assertEquals(200, success.statusCode(), success.body());
        assertEquals(401, send(credential.accessKey(), credential.secret(), id, body).statusCode());
        assertEquals(403, rpc(credential, "REGISTER", "other", payload).statusCode());
        assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(20000))).statusCode());
        var updated = gateways.list(1, 10).getList().getFirst().instances();
        assertEquals(1, updated.size());
        assertEquals(endpoint(20000), updated.getFirst().endpoint());
        assertTrue(updated.getFirst().online());
        for (String invalid : List.of("", "/yicore/rpc", "ftp://business.internal/rpc", "http://" + "user:password" + "@business.internal/rpc",
                "http://business.internal/rpc?key=value", "http://business.internal/rpc#fragment", "http://business.internal:0/rpc",
                "http://business.internal:65536/rpc", "http://business.internal/" + "a".repeat(1024))) {
            assertEquals(400, rpc(credential, "REGISTER", "demo_rpc", registration(invalid)).statusCode(), invalid);
        }
        assertEquals(400, rpc(credential, "REGISTER", "demo_rpc", Map.of("actions", payload.get("actions"))).statusCode());
        assertEquals(endpoint(20000), gateways.list(1, 10).getList().getFirst().instances().getFirst().endpoint());
        var expired = http.send(HttpRequest.newBuilder(URI.create(platform() + REGISTRY_PATH)).header("Content-Type", "application/json")
                .header(KEY, credential.accessKey()).header(TIME, "1").header(NONCE, UUID.randomUUID().toString()).header(SIGNATURE, "forged")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, expired.statusCode());
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(platform() + "/api/engine/gateway/providers")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test void editingProviderDetailsKeepsRegisteredInstancesAndCredentials() throws Exception {
        var credential = gateways.create(form(true));
        assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        gateways.update(credential.id(), new GatewayService.ProviderForm("demo_rpc", "新的网关名称", "更新说明", true, gateways.byCode("demo_rpc").revision()));
        var updated = gateways.list(1, 10).getList().getFirst();
        assertEquals("新的网关名称", updated.name());
        assertEquals("更新说明", updated.description());
        assertEquals(credential.accessKey(), updated.accessKey());
        assertTrue(updated.instances().getFirst().online());
        assertEquals(200, rpc(credential, "HEARTBEAT", "demo_rpc", Map.of()).statusCode());
        assertEquals(endpoint(19999), gateways.select("demo_rpc", GatewayService.RouteStrategy.FIRST).instance().endpoint());
    }

    @Test void staleManagementEditCannotUndoDisablementAndRuntimeTrafficDoesNotChangeRevision() throws Exception {
        var credential = gateways.create(form(true));
        var openedByA = gateways.view(gateways.byCode("demo_rpc"));
        assertEquals(1, openedByA.revision());
        assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        assertEquals(200, rpc(credential, "HEARTBEAT", "demo_rpc", Map.of()).statusCode());
        gateways.select("demo_rpc", GatewayService.RouteStrategy.ROUND_ROBIN);
        assertEquals(openedByA.revision(), gateways.byCode("demo_rpc").revision());
        gateways.update(credential.id(), new GatewayService.ProviderForm("demo_rpc", "Stopped by B", "", false, openedByA.revision()));
        var stale = new GatewayService.ProviderForm("demo_rpc", "Renamed by A", "", true, openedByA.revision());
        assertEquals(409, assertThrows(com.yicore.common.exception.BizException.class,
                () -> gateways.update(credential.id(), stale)).getCode());
        var current = gateways.byCode("demo_rpc");
        assertFalse(current.enabled()); assertEquals("Stopped by B", current.name());
        assertEquals(2, current.revision());
        assertEquals(400, assertThrows(com.yicore.common.exception.BizException.class,
                () -> gateways.update(credential.id(), form(true))).getCode());
        gateways.update(credential.id(), new GatewayService.ProviderForm("demo_rpc", "Explicitly enabled", "", true, current.revision()));
        assertTrue(gateways.byCode("demo_rpc").enabled());
    }

    @Test void expiredLeasesMustRegisterAgainAndCredentialRotationRevokesInstances() throws Exception {
        var credential = gateways.create(form(true));
        assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        assertEquals(200, rpc(credential, "HEARTBEAT", "demo_rpc", Map.of()).statusCode());
        jdbc.update("UPDATE yc_gateway_instance SET expires_at = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP)");
        assertFalse(gateways.list(1, 10).getList().getFirst().instances().getFirst().online());
        assertEquals(409, rpc(credential, "HEARTBEAT", "demo_rpc", Map.of()).statusCode());
        assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        var next = gateways.rotate(credential.id());
        assertFalse(gateways.list(1, 10).getList().getFirst().instances().getFirst().online());
        assertEquals(401, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        assertEquals(200, rpc(next, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        gateways.update(next.id(), new GatewayService.ProviderForm("demo_rpc", "测试业务网关", "", false, gateways.byCode("demo_rpc").revision()));
        assertFalse(gateways.list(1, 10).getList().getFirst().instances().getFirst().online());
        assertEquals(401, rpc(next, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
    }

    @Test void tenantsCannotReadOrModifyEachOthersRegistrationCredentials() {
        var credential = gateways.create(form(true));
        LoginUser user = new LoginUser(); user.setUserId(9988L); user.setTenantId(2L); SecurityContext.set(user);
        assertTrue(gateways.list(1, 10).getList().isEmpty());
        assertThrows(com.yicore.common.exception.BizException.class, () -> gateways.rotate(credential.id()));
        assertThrows(com.yicore.common.exception.BizException.class, () -> actions.getSubject("demo_rpc"));
    }

    @Test void demoInitializationCreatesProviderOnceAndPreservesManagedConfiguration() throws Exception {
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        var initializer = new DemoSmsGatewayInitializer(jdbc, cipher, "gw_sms_test", secret);
        initializer.run(null);
        var seeded = gateways.byCode("demo_sms");
        assertEquals(1, seeded.tenantId());
        assertEquals("演示短信网关", seeded.name());
        assertTrue(seeded.actions().isEmpty());
        assertTrue(gateways.view(seeded).instances().isEmpty());
        assertNotEquals(secret, seeded.secretCiphertext());
        assertEquals(secret, gateways.secret(seeded));
        var credential = new GatewayService.Credential(seeded.id(), seeded.accessKey(), secret);
        assertEquals(200, rpc(credential, "REGISTER", "demo_sms", registration(endpoint(19999))).statusCode());
        gateways.update(seeded.id(), new GatewayService.ProviderForm("demo_sms", "已编辑名称", "保留说明", false, seeded.revision()));
        gateways.rotate(seeded.id());
        var managed = gateways.byCode("demo_sms");
        initializer.run(null);
        assertEquals(managed, gateways.byCode("demo_sms"));
        assertEquals(1, gateways.list(1, 10).getList().size());
        assertEquals(1, gateways.view(managed).instances().size());
        assertFalse(managed.enabled());
    }

    @Test void demoInitializationRejectsMissingCredentialsAndAccessKeyCollisions() {
        var invalid = new DemoSmsGatewayInitializer(jdbc, cipher, "", "");
        assertThrows(IllegalStateException.class, () -> invalid.run(null));
        assertNull(gateways.byCode("demo_sms"));
        var existing = gateways.create(form(true));
        var collision = new DemoSmsGatewayInitializer(jdbc, cipher, existing.accessKey(), existing.secret());
        assertThrows(IllegalStateException.class, () -> collision.run(null));
        assertNull(gateways.byCode("demo_sms"));
        assertEquals(existing.accessKey(), gateways.byCode("demo_rpc").accessKey());
    }

    @Test void providerHttpContractReturnsPagesAndRequiresAuthentication() throws Exception {
        for (int i = 0; i < 3; i++) gateways.create(new GatewayService.ProviderForm("http_page_" + i, "HTTP分页 " + i, "", true, null));
        jdbc.update("UPDATE yc_user SET must_change_password = 0 WHERE id = 9988");
        jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9988, 1)");
        String token = jwt.createToken(9988L, "gateway-test", "gateway-test", jdbc.queryForObject("SELECT token_version FROM yc_user WHERE id = 9988", Long.class));
        var url = URI.create(platform() + "/api/engine/gateway/providers?current=2&size=2");
        assertEquals(401, http.send(HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        var response = http.send(HttpRequest.newBuilder(url).header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        var page = json.readTree(response.body()).path("data");
        assertEquals(3, page.path("total").asInt()); assertEquals(2, page.path("current").asInt()); assertEquals(2, page.path("size").asInt());
        assertEquals(1, page.path("list").size()); assertEquals("http_page_2", page.path("list").get(0).path("code").asText());
        long id = page.path("list").get(0).path("id").asLong();
        var update = HttpRequest.newBuilder(URI.create(platform() + "/api/engine/gateway/providers/" + id))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(new GatewayService.ProviderForm("http_page_2", "更新名称", "", true, page.path("list").get(0).path("revision").asInt())))).build();
        assertEquals(200, http.send(update, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("更新名称", gateways.byCode("http_page_2").name());
        var stale = http.send(update, HttpResponse.BodyHandlers.ofString());
        assertEquals(409, stale.statusCode());
        assertEquals(409, json.readTree(stale.body()).path("code").asInt());
        assertTrue(json.readTree(stale.body()).has("data"), "Conflict responses must retain the UI API envelope");
        var missingRevision = HttpRequest.newBuilder(URI.create(platform() + "/api/engine/gateway/providers/" + id))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("code", "http_page_2", "name", "旧客户端", "description", "", "enabled", true)))).build();
        assertEquals(400, http.send(missingRevision, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("更新名称", gateways.byCode("http_page_2").name());
        var rotate = HttpRequest.newBuilder(URI.create(platform() + "/api/engine/gateway/providers/" + id + "/rotate"))
                .header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.noBody()).build();
        var rotated = http.send(rotate, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rotated.statusCode());
        assertEquals(id, json.readTree(rotated.body()).path("data").path("id").asLong());
    }

    @Test void providerPagesBatchInstancesAndKeepTenantBoundsAndTruncation() throws Exception {
        var ids = new ArrayList<Long>();
        for (int i = 0; i < 5; i++) ids.add(gateways.create(new GatewayService.ProviderForm("page_" + i, "分页网关 " + i, "", i != 3, null)).id());
        for (long id : List.of(ids.get(2), ids.get(3))) {
            for (int i = 0; i < 205; i++) jdbc.update("INSERT INTO yc_gateway_instance(provider_id, instance_id, endpoint, ip, expires_at) VALUES (?, ?, ?, '127.0.0.1', TIMESTAMPADD(DAY, -1, CURRENT_TIMESTAMP(3)))", id, "old_" + i, endpoint(20000 + i));
            jdbc.update("INSERT INTO yc_gateway_instance(provider_id, instance_id, endpoint, ip, expires_at) VALUES (?, 'online', ?, '127.0.0.1', TIMESTAMPADD(HOUR, 1, CURRENT_TIMESTAMP(3)))", id, endpoint(19999));
        }
        long otherTenant = 99991;
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (?, 'gateway_pagination_other', '其他租户')", otherTenant);
        var user = SecurityContext.get(); user.setTenantId(otherTenant);
        try { gateways.create(new GatewayService.ProviderForm("page_other", "不可见网关", "", true, null)); }
        finally { user.setTenantId(1L); }

        var statements = new java.util.concurrent.atomic.AtomicInteger();
        var dataSource = new org.springframework.jdbc.datasource.AbstractDataSource() {
            public java.sql.Connection getConnection() throws java.sql.SQLException {
                var connection = jdbc.getDataSource().getConnection();
                return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{java.sql.Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement")) statements.incrementAndGet();
                    try { return method.invoke(connection, args); }
                    catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                });
            }
            public java.sql.Connection getConnection(String username, String password) throws java.sql.SQLException { return getConnection(); }
        };
        var service = new GatewayService(new JdbcTemplate(dataSource), json, cipher);
        var page = service.list(2, 2);
        assertEquals(3, statements.get(), "Count, provider page and one bounded instance query");
        assertEquals(5, page.getTotal()); assertEquals(2, page.getCurrent()); assertEquals(2, page.getSize());
        assertEquals(List.of(ids.get(2), ids.get(3)), page.getList().stream().map(GatewayService.ProviderView::id).toList());
        for (var row : page.getList()) { assertEquals(200, row.instances().size()); assertTrue(row.instancesTruncated()); assertEquals("online", row.instances().getFirst().instanceId()); }
        assertTrue(page.getList().getFirst().instances().getFirst().online());
        assertFalse(page.getList().getLast().instances().getFirst().online());
        statements.set(0);
        assertEquals(5, service.list(1, 1000).getList().size());
        assertEquals(3, statements.get(), "Query count must not grow with the provider count");
        var normalized = service.list(-1, 1000); assertEquals(1, normalized.getCurrent()); assertEquals(100, normalized.getSize());
        statements.set(0);
        var empty = service.list(Integer.MAX_VALUE, 100);
        assertEquals(5, empty.getTotal()); assertTrue(empty.getList().isEmpty()); assertEquals(2, statements.get());
    }

    private GatewayService.ProviderForm form(boolean enabled) { return new GatewayService.ProviderForm("demo_rpc", "测试业务网关", "", enabled, null); }

    @Test void offlineHistoryIsBoundedAndDoesNotParticipateInRouting() throws Exception {
        var credential = gateways.create(form(true));
        assertEquals(200, rpc(credential, "REGISTER", "demo_rpc", registration(endpoint(19999))).statusCode());
        for (int i = 0; i < 205; i++) jdbc.update("INSERT INTO yc_gateway_instance(provider_id, instance_id, endpoint, ip, expires_at) VALUES (?, ?, ?, '127.0.0.1', TIMESTAMPADD(DAY, -2, CURRENT_TIMESTAMP(3)))",
                credential.id(), "old_" + i, endpoint(20000 + i));
        jdbc.update("INSERT INTO yc_gateway_instance(provider_id, instance_id, endpoint, ip, expires_at) VALUES (?, 'recent', ?, '127.0.0.1', TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(3)))", credential.id(), endpoint(20500));
        var view = gateways.view(gateways.byCode("demo_rpc"));
        assertEquals(200, view.instances().size()); assertTrue(view.instancesTruncated());
        assertTrue(view.instances().getFirst().online());
        for (var strategy : GatewayService.RouteStrategy.values()) assertEquals("a", gateways.select("demo_rpc", strategy).instance().instanceId());
        assertEquals(200, rpc(credential, "HEARTBEAT", "demo_rpc", Map.of()).statusCode());
        gateways.cleanupInstances();
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM yc_gateway_instance WHERE provider_id = ?", Integer.class, credential.id()));
        var cleaned = gateways.view(gateways.byCode("demo_rpc"));
        assertFalse(cleaned.instancesTruncated());
        assertEquals(Set.of("a", "recent"), cleaned.instances().stream().map(GatewayService.Instance::instanceId).collect(java.util.stream.Collectors.toSet()));
        assertEquals("a", gateways.select("demo_rpc", GatewayService.RouteStrategy.FIRST).instance().instanceId());
    }
    private Map<String, Object> registration(String endpoint) { return Map.of("endpoint", endpoint, "actions", List.of(new Action("echo", "回声", "", false, List.of(new Param("message", "消息", "string", true, List.of(), "", ""))))); }
    private String platform() { return "http://127.0.0.1:" + port; }
    private static String endpoint(int port) { return "http://127.0.0.1:" + port + "/yicore/rpc"; }
    private static int freePort() throws Exception { try (var socket = new java.net.ServerSocket(0)) { return socket.getLocalPort(); } }
    private GatewayClient start(GatewayService.Credential credential, int port, String instance) throws Exception {
        var client = new GatewayClient(new GatewayClient.Config(platform(), "demo_rpc", instance, endpoint(port), "127.0.0.1", port, credential.accessKey(), credential.secret(), GatewayClient.Config.DEFAULT_NONCE_CAPACITY), new Echo(instance));
        clients.add(client); client.start(); return client;
    }
    private static void awaitRegistered(GatewayClient... clients) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        while (Arrays.stream(clients).anyMatch(c -> !c.isRegistered()) && System.nanoTime() < deadline) Thread.sleep(50);
        assertTrue(Arrays.stream(clients).allMatch(GatewayClient::isRegistered), "业务应用应通过真实 HTTP 注册成功");
    }
    private Map<?, ?> invoke(GatewayService.RouteStrategy strategy) {
        return (Map<?, ?>) processor.execute(new ActionTriggerConfig("demo_rpc", "echo", Map.of("message", "你好"), true, false, strategy, GatewayActionContract.hash(gateways.byCode("demo_rpc").actions().getFirst())),
                new ExecutionControl() { public void checkpoint() { } public long remainingMillis() { return 5000; } });
    }
    private HttpResponse<String> rpc(GatewayService.Credential credential, String method, String code, Map<String, Object> payload) throws Exception {
        String nonce = UUID.randomUUID().toString(); return send(credential.accessKey(), credential.secret(), nonce, json.writeValueAsBytes(new Request(VERSION, nonce, method, code, "a", payload)));
    }
    private HttpResponse<String> send(String key, String secret, String nonce, byte[] body) throws Exception {
        String timestamp = Long.toString(System.currentTimeMillis());
        return http.send(HttpRequest.newBuilder(URI.create(platform() + REGISTRY_PATH)).timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .header(KEY, key).header(TIME, timestamp).header(NONCE, nonce).header(SIGNATURE, GatewaySignatures.sign(secret, "REQUEST", key, timestamp, nonce, body))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    @ActionSubject(code = "demo_rpc", name = "测试业务网关", type = "TEST")
    public static class Echo {
        private final String instance; public Echo(String instance) { this.instance = instance; }
        @ActionMethod(code = "echo", name = "回声")
        public Map<String, String> echo(@ActionParam(name = "message", label = "消息", required = true) String message) { INVOCATIONS.incrementAndGet(); return Map.of("instance", instance, "message", message); }
    }
    @ActionSubject(code = "demo_rpc", name = "Changed gateway", type = "TEST")
    public static class ChangedEcho {
        @ActionMethod(code = "echo", name = "Changed echo")
        public Map<String, String> echo(@ActionParam(name = "message", label = "消息", required = true, defaultValue = "changed") String message) {
            INVOCATIONS.incrementAndGet(); return Map.of("instance", "b", "message", message);
        }
    }

    @ActionSubject(code = "demo_rpc", name = "空类型", type = "TEST")
    public static class EmptyParameterType {
        @ActionMethod(code = "echo", name = "回声")
        public String echo(@ActionParam(name = "message", label = "消息", type = "") String message) { return message; }
    }
    @ActionSubject(code = "demo_rpc", name = "空白类型", type = "TEST")
    public static class BlankParameterType {
        @ActionMethod(code = "echo", name = "回声")
        public String echo(@ActionParam(name = "message", label = "消息", type = " ") String message) { return message; }
    }
}
