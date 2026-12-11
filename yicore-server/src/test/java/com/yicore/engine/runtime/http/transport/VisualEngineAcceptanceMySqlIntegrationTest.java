/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.*;
import com.yicore.engine.component.*;
import com.yicore.engine.dataaccess.*;
import com.yicore.engine.flow.*;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.*;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL and HTTP reference scenario; localhost is allowed only by this test's transport. */
@SpringBootTest(classes = com.yicore.server.YicoreApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Import(VisualEngineAcceptanceMySqlIntegrationTest.LocalTransport.class)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisualEngineAcceptanceMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33309/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SUFFIX = UUID.randomUUID().toString().replace("-", ""), SCHEMA = "yc_accept_" + SUFFIX, EXTERNAL = "yc_policy_" + SUFFIX;
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    private static final Map<String, Object> TEXT = Map.of("type", "string"), NUMBER = Map.of("type", "number"), EMPTY = object(Map.of());
    private static HttpServer http;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> URL + SCHEMA + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("yicore.security.jwt-secret", () -> "acceptance-integration-secret-01234567890123456789"); r.add("yicore.security.bootstrap-token", () -> "acceptance-integration-bootstrap-0123456789");
        r.add("yicore.datasource.master-key", () -> Base64.getEncoder().encodeToString(new byte[32])); r.add("yicore.runtime.enabled", () -> "false");
        r.add("yicore.runtime.worker-jar", () -> Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + SCHEMA);
    }
    @BeforeAll static void infrastructure() throws Exception {
        var external = new JdbcTemplate(new DriverManagerDataSource(URL + EXTERNAL + OPTIONS, USER, PASSWORD));
        external.execute("CREATE TABLE order_policy (threshold DECIMAL(10,2) NOT NULL)"); external.update("INSERT INTO order_policy VALUES (100.00)");
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/customer", exchange -> { byte[] bytes = "{\"name\":\"  Ada  \",\"joined\":\"2024/02/29\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8); exchange.sendResponseHeaders(200, bytes.length); try (var out = exchange.getResponseBody()) { out.write(bytes); } }); http.start();
    }
    @AfterAll static void cleanup() {
        if (http != null) http.stop(0);
        var root = new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD));
        for (String db : List.of(SCHEMA, EXTERNAL)) root.execute("DROP DATABASE IF EXISTS " + db);
    }
    @TestConfiguration static class LocalTransport {
        @Bean @Primary OutboundHttpTransport localTransport() {
            return new OkHttpOutboundHttpTransport(2097152, new HttpOutboundUrlPolicy(InetAddress::getAllByName, (scheme, port) -> true, address -> false), OkHttpClient.Builder::new);
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired FlowDraftService flows;
    @Autowired FlowExtractionService extraction;
    @Autowired RuntimeCompiler compiler;
    @Autowired MutableComponentRegistry registry;
    @Autowired ConnectionService connections;
    @Autowired DataOperationService operations;
    @Autowired BusinessComponentService components;
    @BeforeEach void identity() {
        jdbc.update("INSERT IGNORE INTO yc_user(id, username, password_hash) VALUES (9971, 'acceptance-developer', 'unused'), (9972, 'acceptance-business', 'unused')"); jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9971, 1), (9972, 3)");
        var actor = new LoginUser(); actor.setTenantId(1L); actor.setUserId(9971L); actor.setUserName("acceptance-developer"); actor.setTokenVersion(1L); actor.setSuperAdmin(true); SecurityContext.set(actor);
    }
    @AfterEach void clear() { SecurityContext.clear(); }

    @Test void orderReferenceUsesRealHttpAndMysqlAndKeepsExtractionEquivalentAcrossTwoBusinessFlows() throws Exception {
        String httpConnection = connections.save(null, new ConnectionRequest("客户 API", ConnectorType.HTTP, "test", Map.of("baseUrl", origin()), null, true));
        var customer = operation("customer_profile", ConnectorType.HTTP, httpConnection, Map.of("path", "/customer/${id}"), object(Map.of("id", TEXT)), object(Map.of("name", TEXT, "joined", TEXT)));
        var policy = operation("order_threshold", ConnectorType.MYSQL, connections.save(null, mysql()), Map.of("sql", "SELECT threshold FROM order_policy", "single", true), EMPTY, object(Map.of("threshold", NUMBER)));
        var document = orderFlow(customer, policy); long id = Long.parseLong(flows.create(new FlowModels.SaveRequest("订单受理参考", null, document)));
        var before = publish(id); var input = Map.<String, Object>of("id", "C1", "amount", " 120.50 "); var expected = execute(before, input);
        assertEquals(Map.of("name", "ADA", "joined", "2024-02-29"), expected); assertEquals(List.of("yes"), decisions);
        var draft = flows.get(id); var extracted = extraction.extract(id, new FlowExtractionService.Request(draft.revision(), draft.documentHash(), Set.of("customer", "clean"), Map.of(), Map.of(), "standard_customer", "标准客户资料", "", "客户"));
        var after = publish(id); assertEquals(expected, execute(after, input));
        var reusable = flows.get(id).document(); var developer = SecurityContext.get();
        for (String permission : List.of("component:read", "component:use")) grant("COMPONENT", extracted.componentId(), permission);
        for (String permission : List.of("datasource:read", "datasource:use")) grant("OPERATION", policy.id(), permission);
        var business = new LoginUser(); business.setTenantId(1L); business.setUserId(9972L); business.setUserName("acceptance-business"); business.setPermissions(new HashSet<>(jdbc.queryForList("SELECT permission_code FROM yc_role_permission WHERE role_id = 3", String.class))); SecurityContext.set(business);
        long second = Long.parseLong(flows.create(new FlowModels.SaveRequest("业务人员订单流程", null, reusable)));
        var businessValidation = flows.validate(second, 1); assertTrue(businessValidation.success(), businessValidation.diagnostics().toString());
        assertThrows(BizException.class, () -> flows.publish(second, new FlowModels.PublishRequest(1, businessValidation.documentHash(), businessValidation.version(), businessValidation.compiledHash())));
        SecurityContext.set(developer); var secondRelease = publish(second); SecurityContext.set(business);
        assertEquals(expected, execute(secondRelease, input)); assertEquals(List.of("yes"), decisions); execute(secondRelease, Map.of("id", "C1", "amount", "10")); assertEquals(List.of("no"), decisions);
        assertThrows(BizException.class, () -> components.draft(Long.parseLong(extracted.componentId()))); assertThrows(BizException.class, () -> connections.get(Long.parseLong(httpConnection))); assertThrows(BizException.class, () -> operations.draft(Long.parseLong(customer.id())));
        SecurityContext.set(developer);
        for (int i = 0; i < 10; i++) execute(after, input);
        var timings = new ArrayList<Double>(); long started = System.nanoTime();
        for (int i = 0; i < 100; i++) { long sample = System.nanoTime(); assertEquals(expected, execute(after, input)); timings.add((System.nanoTime() - sample) / 1_000_000.0); }
        double seconds = (System.nanoTime() - started) / 1_000_000_000.0; Collections.sort(timings);
        Path report = Path.of("../.tmp/visual-engine-implementation/order-reference-performance.json"); Files.createDirectories(report.getParent());
        Files.writeString(report, json.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("samples", 100, "warmup", 10, "p50Ms", timings.get(49), "p95Ms", timings.get(94), "p99Ms", timings.get(98), "requestsPerSecond", 100 / seconds, "includes", "MySQL artifact compilation, real HTTP and external MySQL, component invocation; excludes HTTP API/auth/trace persistence")));
        assertTrue(timings.get(94) < 1000, "Reference scenario p95 exceeds the local target");
    }
    private void grant(String type, String id, String permission) { jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, ?, ?, ?)", type, id, permission); }
    private String origin() { return "http://127.0.0.1:" + http.getAddress().getPort(); }
    private ConnectionRequest mysql() { var uri = URI.create(URL.substring(5)); return new ConnectionRequest("规则库", ConnectorType.MYSQL, "test", Map.of("host", "127.0.0.1", "port", uri.getPort(), "database", EXTERNAL, "username", USER, "password", PASSWORD, "sslMode", "DISABLED"), null, true); }


    private OperationContract operation(String code, ConnectorType type, String connection, Map<String, Object> definition, Map<String, Object> input, Map<String, Object> data) {
        connections.saveEnvironmentMapping(Long.parseLong(connection), new EnvironmentConnectionMapping("production", connection, connection));
        String id = operations.save(null, new OperationRequest(code, code, "", type, connection, definition, input, object(Map.of("data", data)), null)); return operations.publish(Long.parseLong(id), 1);
    }
    private record Release(long id, int version) { }
    private Release publish(long id) { var draft = flows.get(id); var valid = flows.validate(id, draft.revision()); assertTrue(valid.success(), valid.diagnostics().toString()); flows.publish(id, new FlowModels.PublishRequest(valid.revision(), valid.documentHash(), valid.version(), valid.compiledHash())); return new Release(id, valid.version()); }
    private final List<String> decisions = new ArrayList<>();
    private Map<String, Object> execute(Release release, Map<String, Object> input) {
        var ir = IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, release.id(), release.version()));
        decisions.clear(); var defaults = ExecutionOptions.defaults();
        var result = new TreeChainRuntime(compiler, registry).execute(compiler.compile(ir), input, new ExecutionOptions(null, event -> {
            if (event.type().name().equals("NODE_SUCCEEDED")) {
                if ("__flow_yes_map".equals(event.nodeId())) decisions.add("yes");
                if ("__flow_no_map".equals(event.nodeId())) decisions.add("no");
            }
        }, defaults.cancellationSource(), defaults.clock(), null, null)); assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error())); return result.output();
    }
    private FlowDocument orderFlow(OperationContract customer, OperationContract policy) {
        var profile = object(Map.of("name", TEXT, "joined", TEXT)); var status = object(Map.of("status", TEXT));
        var nodes = List.of(Map.of("id", "start", "kind", "START"),
                Map.of("id", "customer", "kind", "DATA", "operationCode", customer.code(), "operationVersion", 1, "inputs", Map.of("id", Map.of("kind", "INPUT", "path", List.of("id")))),
                Map.of("id", "clean", "kind", "MAP", "outputSchema", profile, "inputs", Map.of("name", transformed("customer", List.of("data", "name"), List.of(Map.of("function", "TRIM", "version", 1), Map.of("function", "UPPER", "version", 1))), "joined", transformed("customer", List.of("data", "joined"), List.of(Map.of("function", "DATE_ISO", "version", 1, "format", "yyyy/MM/dd"))))),
                Map.of("id", "policy", "kind", "DATA", "operationCode", policy.code(), "operationVersion", 1),
                Map.of("id", "amount", "kind", "MAP", "outputSchema", object(Map.of("value", NUMBER)), "inputs", Map.of("value", Map.of("kind", "INPUT", "path", List.of("amount"), "steps", List.of(Map.of("function", "TRIM", "version", 1), Map.of("function", "TO_NUMBER", "version", 1))))),
                Map.of("id", "decision", "kind", "IF", "condition", Map.of("logic", "RULE", "operator", "GE", "left", node("amount", "value"), "right", node("policy", "data", "threshold"))),
                Map.of("id", "yes", "kind", "MAP", "outputSchema", status, "inputs", Map.of("status", Map.of("kind", "CONSTANT", "value", "accepted"))),
                Map.of("id", "no", "kind", "MAP", "outputSchema", status, "inputs", Map.of("status", Map.of("kind", "CONSTANT", "value", "review"))),
                Map.of("id", "end", "kind", "END", "inputs", Map.of("name", node("clean", "name"), "joined", node("clean", "joined"))));
        var edges = List.of(edge("start", "customer", null), edge("customer", "clean", null), edge("clean", "policy", null), edge("policy", "amount", null), edge("amount", "decision", null), edge("decision", "yes", "TRUE"), edge("decision", "no", "FALSE"), edge("yes", "end", null), edge("no", "end", null));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", object(Map.of("id", TEXT, "amount", TEXT)), "outputSchema", object(Map.of("name", TEXT, "joined", TEXT)), "nodes", nodes, "edges", edges), FlowDocument.class);
    }
    private static Map<String, Object> node(String id, String... path) { return Map.of("kind", "NODE", "nodeId", id, "path", List.of(path)); }
    private static Map<String, Object> transformed(String id, List<String> path, List<Map<String, Object>> steps) { return Map.of("kind", "NODE", "nodeId", id, "path", path, "steps", steps); }
    private static Map<String, Object> object(Map<String, Object> properties) { return Map.of("type", "object", "properties", properties, "required", new ArrayList<>(properties.keySet())); }
    private static Map<String, Object> edge(String from, String to, String port) { var edge = new LinkedHashMap<String, Object>(); edge.put("id", from + to); edge.put("source", from); edge.put("target", to); edge.put("port", port); return edge; }
}
