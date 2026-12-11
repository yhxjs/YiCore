/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.component.*;
import com.yicore.engine.runtime.registry.PublishedReferenceClosureBuilder;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.version.RetainedVersionReferenceService;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.TreeChainRuntime;
import com.yicore.runtime.ir.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import static com.yicore.engine.component.BusinessComponentModels.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BusinessComponentMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final java.util.List<String> SCHEMAS = new java.util.ArrayList<>();
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    private static final Map<String, Object> INPUT = Map.of("type", "object", "properties",
            Map.of("name", Map.of("type", "string", "title", "客户姓名", "default", "visitor")));
    private static final Map<String, Object> OUTPUT = Map.of("type", "object", "properties",
            Map.of("greeting", Map.of("type", "string")), "required", List.of("greeting"));
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        String schema = "yc_components_it_" + UUID.randomUUID().toString().replace("-", "");
        SCHEMAS.add(schema);
        registry.add("spring.datasource.url", () -> URL + schema + OPTIONS);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("yicore.security.jwt-secret", () -> "component-integration-secret-01234567890123456789");
        registry.add("yicore.security.bootstrap-token", () -> "component-integration-bootstrap-0123456789");
        registry.add("yicore.runtime.enabled", () -> "false");
        registry.add("yicore.runtime.worker-jar", () -> Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        registry.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + schema);
    }
    @AfterAll static void removeTestDatabase() {
        for (String schema : SCHEMAS) new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD)).execute("DROP DATABASE IF EXISTS " + schema);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired BusinessComponentService service;
    @Autowired ComponentArtifactRepository components;
    @Autowired RuntimeCompiler compiler;
    @Autowired MutableComponentRegistry registry;
    @Autowired ResourceAccessService access;
    @Autowired com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    @Autowired ComponentExecutionAudit executionAudit;
    @Autowired com.yicore.engine.flow.FlowDraftService flows;
    private long implementationId;
    @Autowired PublishedReferenceClosureBuilder closure;
    private LoginUser admin;
    private BusinessComponentExecutionService execution;

    @BeforeEach void setUp() {
        jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (9901, 'component-developer', 'unused'), (9902, 'component-business', 'unused')");
        jdbc.update("INSERT INTO yc_user_role VALUES (9901, 1), (9902, 3)");
        admin = new LoginUser(); admin.setTenantId(1L); admin.setUserId(9901L); admin.setUserName("component-developer"); admin.setTokenVersion(1L); admin.setSuperAdmin(true);
        SecurityContext.set(admin);
        var beans = new StaticListableBeanFactory(); beans.addBean("runtime", new TreeChainRuntime(compiler, registry));
        execution = new BusinessComponentExecutionService(access, components, compiler, beans.getBeanProvider(ChainRuntime.class), jdbc, json, executionAudit);
        execution.setReleases(releases);
    }
    @AfterEach void clearIdentity() { SecurityContext.clear(); }

    @Test void draftPageBatchesRulesAndVersionsAndPreservesAuthorization() {
        var counting = new CountingJdbc(jdbc.getDataSource());
        var scoped = new ResourceAccessService(counting, null);
        var drafts = new com.yicore.engine.flow.FlowDraftService(counting, json, null, scoped, null, null, null, null, null);
        var listing = new BusinessComponentService(counting, json, scoped, null, null, null, null, null, null, null, drafts, null);
        var ids = new java.util.ArrayList<Long>();
        for (int i = 0; i < 31; i++) {
            long id = Long.parseLong(service.save(null, new DraftRequest("bulk_" + i, "Bulk " + i, "", "", implementation("TRIM"), null)));
            ids.add(id);
        }
        long published = ids.get(30);
        var receipt = service.validate(published, 1);
        service.publish(published, new PublishRequest(1, receipt.compiledHash()));
        var expected = service.draft(published);
        counting.queries = 0;
        assertEquals(1, listing.drafts("Bulk 30", 1).getTotal());
        int singleQueries = counting.queries;
        counting.queries = 0;
        var page = listing.drafts("Bulk ", 1);
        assertEquals(31, page.getTotal()); assertEquals(30, page.getList().size());
        assertEquals(expected, page.getList().getFirst());
        assertEquals(singleQueries, counting.queries, "A full page must not multiply SQL queries");
        assertTrue(counting.queries <= 5, "Drafts, versions and permissions must load in batches");
        assertEquals(List.of(Long.toString(ids.getFirst())), listing.drafts("Bulk ", 2).getList().stream().map(DraftView::id).toList());

        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (9903, 'bulk-other', 'Other')");
        jdbc.update("UPDATE yc_component SET tenant_id = 9903 WHERE id = ?", published);
        jdbc.update("UPDATE yc_chain_draft SET tenant_id = 9903 WHERE id = ?", published);
        jdbc.update("UPDATE yc_resource_owner SET user_id = 9902 WHERE resource_type = 'COMPONENT' AND resource_id = ?", Long.toString(ids.get(1)));
        jdbc.update("INSERT INTO yc_resource_grant(resource_type, resource_id, role_id, permission_code) VALUES ('COMPONENT', ?, 3, 'component:implementation:read'), ('COMPONENT', ?, 3, 'component:implementation:read')",
                Long.toString(ids.get(2)), Long.toString(published));
        admin.setSuperAdmin(false); admin.setUserId(9902L); admin.setPermissions(Set.of("component:implementation:read"));
        counting.queries = 0;
        var visible = listing.drafts("Bulk ", 1);
        assertEquals(2, visible.getTotal());
        assertEquals(Set.of(Long.toString(ids.get(1)), Long.toString(ids.get(2))), visible.getList().stream().map(DraftView::id).collect(java.util.stream.Collectors.toSet()));
        assertTrue(visible.getList().stream().allMatch(row -> row.permissions().contains("component:implementation:read") && row.draft().document() != null));
        assertTrue(counting.queries <= 7);
        assertEquals(Set.of(Long.toString(ids.get(1)), Long.toString(ids.get(2))), drafts.componentDrafts(ids.stream().map(String::valueOf).toList()).keySet());
        jdbc.update("DELETE FROM yc_resource_grant WHERE resource_type = 'COMPONENT' AND resource_id = ?", Long.toString(ids.get(2)));
        assertEquals(1, listing.drafts("Bulk ", 1).getTotal());
        assertTrue(listing.drafts("absent", 1).getList().isEmpty());
        admin.setTenantAdmin(true);
        assertEquals(30, listing.drafts("Bulk ", 1).getTotal());
        jdbc.update("UPDATE yc_chain_draft SET owner_component_id = NULL WHERE id = ?", ids.get(3));
        assertTrue(drafts.componentDrafts(List.of(Long.toString(ids.get(3)))).isEmpty());
        assertEquals(403, assertThrows(BizException.class, () -> listing.drafts("Bulk ", 1)).getCode());
    }

    private static final class CountingJdbc extends JdbcTemplate {
        int queries;
        CountingJdbc(javax.sql.DataSource source) { super(source); }
        @Override public <T> T query(org.springframework.jdbc.core.PreparedStatementCreator creator, org.springframework.jdbc.core.PreparedStatementSetter setter, org.springframework.jdbc.core.ResultSetExtractor<T> extractor) {
            queries++; return super.query(creator, setter, extractor);
        }
        @Override public <T> T query(String sql, org.springframework.jdbc.core.ResultSetExtractor<T> extractor) {
            queries++; return super.query(sql, extractor);
        }
    }

    @Test void platformExecutionIsAuditedInTheComponentTenant() {
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (9903, 'component-audit', '组件审计租户')");
        admin.setTenantId(9903L);
        long id = Long.parseLong(service.save(null, draft("TRIM", null)));
        var valid = service.validate(id, 1);
        service.publish(id, new PublishRequest(1, valid.compiledHash()));
        admin.setTenantId(1L);

        assertTrue(execution.execute(id, 1, new ExecuteRequest(Map.of())).success());

        var event = jdbc.queryForMap("SELECT actor_id, actor_name, tenant_id FROM yc_audit_log WHERE action_code = 'component:execute' AND resource_id = ?", Long.toString(id));
        assertEquals(9903L, ((Number) event.get("tenant_id")).longValue());
        assertEquals(9901L, ((Number) event.get("actor_id")).longValue());
        assertEquals("component-developer", event.get("actor_name"));
        admin.setSuperAdmin(false); admin.setTenantId(9903L); admin.setPermissions(Set.of("system:audit:read"));
        assertEquals(1, new com.yicore.server.system.AuditQueryService(jdbc).list("component:execute", 1, 30).getTotal());
    }

    @Test void optionalCategoryFiltersKeepNamedCategoriesVisible() {
        long id = Long.parseLong(service.save(null, draft("TRIM", null)));
        for (String category : new String[] { null, "", "   ", " 客户 " }) {
            assertEquals(1, service.drafts("", category, 1).getTotal());
        }
        assertEquals(0, service.drafts("", "其他", 1).getTotal());
        var validation = service.validate(id, 1);
        service.publish(id, new PublishRequest(1, validation.compiledHash()));
        for (String category : new String[] { null, "", "   ", " 客户 " }) {
            assertEquals(1, service.catalog("", category, 1).getTotal());
        }
        assertEquals(0, service.catalog("", "其他", 1).getTotal());
    }

    @Test void publishesAndExecutesOnlyTheContractWithoutExposingPrivateFields() throws Exception {
        long id = Long.parseLong(service.save(null, draft("TRIM", null)));
        String hash = service.validate(id, 1).compiledHash();
        assertTrue(service.catalog("", 1).getList().isEmpty());
        var publication = service.publish(id, new PublishRequest(1, hash));
        assertEquals(1, publication.version());
        grantConsumer(id);
        var visible = service.catalog("", 1).getList();
        assertEquals(1, visible.size());
        String publicJson = json.writeValueAsString(visible);
        assertFalse(publicJson.contains("implementation")); assertFalse(publicJson.contains("private")); assertFalse(publicJson.contains(hash));
        assertEquals(visible.getFirst(), service.contract("greeting", 1));
        assertFalse(json.writeValueAsString(service.contract("greeting", 1)).contains("implementation"));
        assertEquals(403, assertThrows(BizException.class, () -> service.draft(id)).getCode());
        var first = execution.execute(id, 1, new ExecuteRequest(Map.of()));
        assertTrue(first.success(), first.errorCode());
        assertEquals(Map.of("greeting", "visitor"), first.output());
        assertEquals(Map.of("greeting", "客户"), execution.execute(id, 1, new ExecuteRequest(Map.of("name", "客户"))).output());
        var invalid = execution.execute(id, 1, new ExecuteRequest(Map.of("name", 9)));
        assertFalse(invalid.success()); assertEquals("$/name", invalid.fields().getFirst().path());
        assertEquals("TYPE", invalid.fields().getFirst().code());
        jdbc.update("DELETE FROM yc_resource_grant WHERE resource_type = 'COMPONENT' AND resource_id = ? AND permission_code = 'component:use'", Long.toString(id));
        assertEquals(403, assertThrows(BizException.class, () -> execution.execute(id, 1, new ExecuteRequest(Map.of()))).getCode());
    }

    @Test void immutableVersionsSurviveDraftChangesAndOldImplementationsRemainProtected() {
        long id = Long.parseLong(service.save(null, draft("TRIM", null)));
        String firstHash = service.validate(id, 1).compiledHash();
        implementationId = id;
        service.publish(id, new PublishRequest(1, firstHash));
        var oldConsumer = compiler.compile(callDocument("1"));
        service.save(id, draft("UPPER", 2L));
        String nextHash = service.validate(id, 3).compiledHash();
        assertEquals(Map.of("greeting", "visitor"), execution.execute(id, 1, new ExecuteRequest(Map.of())).output());
        assertEquals(409, assertThrows(BizException.class, () -> service.publish(id, new PublishRequest(2, nextHash))).getCode());
        service.publish(id, new PublishRequest(3, nextHash));
        assertEquals(List.of(2, 1), service.versions(id).stream().map(PublicView::version).toList());
        assertEquals(Map.of("greeting", "VISITOR"), execution.execute(id, 2, new ExecuteRequest(Map.of())).output());
        var result = new TreeChainRuntime(compiler, registry).execute(oldConsumer, Map.of(), com.yicore.runtime.execute.ExecutionOptions.defaults());
        assertEquals(Map.of("result", Map.of("greeting", "visitor")), result.output());
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "DELETE FROM yc_chain_version WHERE chain_id = ? AND version_no = 1", implementationId));
        var snapshot = closure.build();
        assertEquals(2, snapshot.chains().size()); assertTrue(snapshot.publishedRoots().isEmpty());
    }

    private DraftRequest draft(String transform, Long revision) {
        return new DraftRequest("greeting", "客户问候", "公开的客户问候", "客户", implementation(transform), revision);
    }

    @Test void componentDeveloperOwnsUnfinishedRulesWithoutFlowPermissionsAndCanRestore() {
        admin.setSuperAdmin(false);
        admin.setPermissions(Set.of("component:read", "component:use", "component:edit", "component:publish", "component:implementation:read"));
        var tree = json.valueToTree(implementation("TRIM"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) tree).putArray("edges");
        long id = Long.parseLong(service.save(null, new DraftRequest("incomplete", "未完成规则", "", "", json.convertValue(tree, com.yicore.engine.flow.FlowDocument.class), null)));
        assertNull(service.draft(id).rules().validation());
        assertFalse(service.validate(id, 1).success());
        assertEquals(409, assertThrows(BizException.class, () -> service.publish(id, new PublishRequest(1, "invalid"))).getCode());
        service.save(id, new DraftRequest("incomplete", "未完成规则", "", "", implementation("TRIM"), 1L));
        var valid = service.validate(id, 2); assertTrue(valid.success(), valid.diagnostics().toString());
        var rules = service.draft(id).rules();
        assertTrue(service.preview(id, new com.yicore.engine.flow.FlowModels.PreviewRequest(rules.revision(), rules.documentHash(), Map.of("name", " Ada "), Map.of())).success());
        service.publish(id, new PublishRequest(2, valid.compiledHash()));
        assertEquals(403, assertThrows(BizException.class, () -> flows.get(id)).getCode());
        service.restore(id, valid.version(), 3);
        assertNull(service.draft(id).rules().validation());
        assertEquals(Map.of("greeting", "Ada"), execution.execute(id, 1, new ExecuteRequest(Map.of("name", " Ada "))).output());
        admin.setSuperAdmin(true);
        assertTrue(flows.list("", 1).getList().isEmpty());
        assertEquals(403, assertThrows(BizException.class, () -> flows.get(id)).getCode());
    }
    private void grantConsumer(long id) {
        for (String permission : List.of("component:read", "component:use")) jdbc.update(
                "INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, 'COMPONENT', ?, ?)", Long.toString(id), permission);
        var business = new LoginUser(); business.setTenantId(1L); business.setUserId(9902L); business.setUserName("component-business");
        business.setPermissions(Set.of("component:read", "component:use")); business.setRoles(Set.of(3L)); SecurityContext.set(business);
    }
    private com.yicore.engine.flow.FlowDocument implementation(String transform) {
        var internalOutput = Map.<String, Object>of("type", "object", "properties", Map.of(
                "greeting", Map.of("type", "string"), "private", Map.of("type", "string")), "required", List.of("greeting", "private"));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", INPUT, "outputSchema", OUTPUT,
                "nodes", List.of(Map.of("id", "start", "kind", "START"),
                        Map.of("id", "clean", "kind", "MAP", "outputSchema", internalOutput, "inputs", Map.of(
                                "greeting", Map.of("kind", "INPUT", "path", List.of("name"), "steps", List.of(Map.of("function", transform, "version", 1))),
                                "private", Map.of("kind", "CONSTANT", "value", "private-secret-value"))),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("greeting", Map.of("kind", "NODE", "nodeId", "clean", "path", List.of("greeting"))))),
                "edges", List.of(Map.of("id", "first", "source", "start", "target", "clean"), Map.of("id", "last", "source", "clean", "target", "end"))), com.yicore.engine.flow.FlowDocument.class);
    }
    private IrDocument callDocument(String version) {
        var root = json.convertValue(Map.of("id", "call", "type", "COMPONENT_REF", "componentRef", Map.of("code", "greeting", "version", version), "outputMap", Map.of("output", "output.result")), NodeDefinition.class);
        return new IrDocument("1.1", new ChainDefinition("consumer", "调用方", "1", root, List.of()), ExecutionLimits.defaults(), UiMetadata.empty());
    }
}
