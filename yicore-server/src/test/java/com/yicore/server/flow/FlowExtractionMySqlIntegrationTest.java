/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.*;
import com.yicore.engine.flow.*;
import com.yicore.engine.component.BusinessComponentService;
import com.yicore.engine.component.BusinessComponentModels;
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

/** No outer test transaction: each extraction must commit or roll back as one real transaction. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FlowExtractionMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yc_extract_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> URL + SCHEMA + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("yicore.security.jwt-secret", () -> "extraction-integration-secret-01234567890123456789"); r.add("yicore.security.bootstrap-token", () -> "extraction-integration-bootstrap-0123456789");
        r.add("yicore.runtime.enabled", () -> "false"); r.add("yicore.runtime.worker-jar", () -> Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + SCHEMA);
    }
    @AfterAll static void cleanup() { new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD)).execute("DROP DATABASE IF EXISTS " + SCHEMA); }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired FlowDraftService drafts;
    @Autowired FlowExtractionService extraction;
    @Autowired RuntimeCompiler compiler;
    @Autowired MutableComponentRegistry registry;
    @Autowired BusinessComponentService components;
    @BeforeEach void identity() {
        jdbc.update("INSERT IGNORE INTO yc_user(id, username, password_hash) VALUES (9971, 'fragment-author', 'unused')");
        jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9971, 1)");
        var user = new LoginUser(); user.setTenantId(1L); user.setUserId(9971L); user.setUserName("fragment-author"); user.setTokenVersion(1L); user.setSuperAdmin(true); SecurityContext.set(user);
    }
    @AfterEach void clear() { SecurityContext.clear(); }

    @Test void extractsPublishesAndReusesComponentsWhilePreservingOldVersionsAndNestedCalls() {
        long id = Long.parseLong(drafts.create(new SaveRequest("客户资料", null, document()))); var first = publish(id);
        var before = execute(id, first.version(), " Ada ");
        var request = request(id, "normalize_customer", Set.of("clean"));
        var checked = extraction.check(id, request); assertEquals(1, checked.inputs().size()); assertEquals(1, checked.outputs().size());
        var result = extraction.extract(id, request); assertEquals(2, result.revision());
        var draft = drafts.get(id); assertEquals(1, draft.publishedVersion()); assertNull(draft.validation());
        assertEquals(1, draft.document().nodes().stream().filter(n -> n.kind().equals("COMPONENT")).count());
        var second = publish(id); assertEquals(before, execute(id, second.version(), " Ada ")); assertEquals(before, execute(id, first.version(), " Ada "));
        long reused = Long.parseLong(drafts.create(new SaveRequest("复用流程", null, draft.document()))); var reusedVersion = publish(reused);
        assertEquals(Map.of("name", "BOB"), execute(reused, reusedVersion.version(), " Bob "));
        var wrapper = extraction.extract(id, request(id, "nested_customer", Set.of(result.callNodeId()))); var third = publish(id);
        assertEquals(before, execute(id, third.version(), " Ada ")); assertEquals(before, execute(reused, reusedVersion.version(), " Ada "));
        assertNotEquals(wrapper.componentId(), result.componentId());
        var reader = new LoginUser(); reader.setTenantId(1L); reader.setUserId(9972L); reader.setUserName("reader"); reader.setPermissions(Set.of("flow:read")); SecurityContext.set(reader);
        assertEquals(403, assertThrows(BizException.class, () -> extraction.check(id, request)).getCode());
    }
    @Test void duplicateComponentAndStaleDraftRollBackAllCreatedArtifactsAndPreserveTheSource() {
        long first = Long.parseLong(drafts.create(new SaveRequest("第一次封装", null, document())));
        extraction.extract(first, request(first, "unique_customer", Set.of("clean")));
        long second = Long.parseLong(drafts.create(new SaveRequest("待封装", null, document()))); var original = drafts.get(second);
        var counts = counts();
        assertThrows(BizException.class, () -> extraction.extract(second, request(second, "unique_customer", Set.of("clean"))));
        assertEquals(counts, counts()); assertEquals(original.documentHash(), drafts.get(second).documentHash()); assertEquals(1, drafts.get(second).revision());
        var stale = request(second, "fresh_customer", Set.of("clean")); drafts.save(second, new SaveRequest(original.name(), 1L, original.document()));
        var afterSave = counts(); assertEquals(409, assertThrows(BizException.class, () -> extraction.extract(second, stale)).getCode()); assertEquals(afterSave, counts());
    }
    private Map<String, Long> counts() {
        var result = new LinkedHashMap<String, Long>();
        for (String table : List.of("yc_chain_draft", "yc_chain", "yc_chain_version", "yc_flow_version", "yc_component", "yc_component_version", "yc_resource_owner", "yc_audit_log")) result.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        return result;
    }
    @Test void upgradingOneFlowKeepsOtherFlowsOnTheirPinnedVersions() {
        long first = Long.parseLong(drafts.create(new SaveRequest("升级流程", null, document())));
        var extracted = extraction.extract(first, request(first, "evolvable_customer", Set.of("clean"))); var v1 = publish(first);
        long second = Long.parseLong(drafts.create(new SaveRequest("保留旧版", null, drafts.get(first).document()))); var fixed = publish(second);
        long componentId = Long.parseLong(extracted.componentId()); var component = components.draft(componentId); var metadata = component.draft();
        var changed = json.valueToTree(metadata.document());
        changed.path("nodes").forEach(node -> { if (node.path("id").asText().equals("clean")) ((com.fasterxml.jackson.databind.node.ObjectNode) node.path("inputs").path("name").path("steps").get(1)).put("function", "LOWER"); });
        components.save(componentId, new BusinessComponentModels.DraftRequest(metadata.code(), metadata.name(), metadata.description(), metadata.category(), json.convertValue(changed, FlowDocument.class), component.revision()));
        var valid = components.validate(componentId, component.revision() + 1); assertTrue(valid.success(), valid.diagnostics().toString());
        var publication = components.publish(componentId, new BusinessComponentModels.PublishRequest(component.revision() + 1, valid.compiledHash()));
        assertEquals(2, publication.version());
        var current = drafts.get(first); var updated = json.valueToTree(current.document());
        updated.path("nodes").forEach(node -> { if (node.path("componentCode").asText().equals(metadata.code())) ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("componentVersion", 2); });
        drafts.save(first, new SaveRequest(current.name(), current.revision(), json.convertValue(updated, FlowDocument.class))); var upgraded = publish(first);
        assertEquals(Map.of("name", "ada"), execute(first, upgraded.version(), " Ada ")); assertEquals(Map.of("name", "ADA"), execute(second, fixed.version(), " Ada ")); assertEquals(Map.of("name", "ADA"), execute(first, v1.version(), " Ada "));
    }
    private FlowExtractionService.Request request(long id, String code, Set<String> selection) {
        var draft = drafts.get(id); return new FlowExtractionService.Request(draft.revision(), draft.documentHash(), selection, Map.of(), Map.of(), code, "客户标准化", "客户姓名去空白转大写", "客户");
    }
    private Validation publish(long id) { var draft = drafts.get(id); var valid = drafts.validate(id, draft.revision()); assertTrue(valid.success(), valid.diagnostics().toString()); drafts.publish(id, new PublishRequest(valid.revision(), valid.documentHash(), valid.version(), valid.compiledHash())); return valid; }
    private Map<String, Object> execute(long id, int version, String value) {
        var ir = IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, id, version));
        var result = new TreeChainRuntime(compiler, registry).execute(compiler.compile(ir), Map.of("name", value), ExecutionOptions.defaults());
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error())); return result.output();
    }
    private FlowDocument document() {
        var schema = Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string")), "required", List.of("name"));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", schema, "outputSchema", schema,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "clean", "kind", "MAP", "name", "清洗姓名", "outputSchema", schema, "inputs", Map.of("name", Map.of("kind", "INPUT", "path", List.of("name"), "steps", List.of(Map.of("function", "TRIM", "version", 1), Map.of("function", "UPPER", "version", 1))))),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", "clean", "path", List.of("name"))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "clean"), Map.of("id", "b", "source", "clean", "target", "end"))), FlowDocument.class);
    }
}
