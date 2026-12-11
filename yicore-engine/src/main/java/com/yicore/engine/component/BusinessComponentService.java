/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.web.PageResult;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistryResourceType;
import com.yicore.engine.cluster.RegistrySyncAction;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.validate.IrReferenceValidationService;
import com.yicore.engine.validate.ValidateIssue;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.contract.FieldSchema;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import static com.yicore.engine.component.BusinessComponentModels.*;

@Service
public class BusinessComponentService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ResourceAccessService access;
    private final ComponentArtifactRepository components;
    private final PublishedArtifactLoader artifacts;
    private final RuntimeCompiler compiler;
    private final IrReferenceValidationService references;
    private final RegistryClusterSyncPublisherPort registry;
    private final com.yicore.engine.flow.FlowRegressionService regressions;
    private final com.yicore.engine.flow.FlowDraftService rules;
    private final com.yicore.engine.flow.FlowSimulation simulation;
    private final com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    private org.springframework.transaction.support.TransactionTemplate publicationTransaction;
    @org.springframework.beans.factory.annotation.Autowired
    public void setTransactionManager(org.springframework.transaction.PlatformTransactionManager manager) {
        publicationTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        publicationTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public BusinessComponentService(JdbcTemplate jdbc, ObjectMapper json, ResourceAccessService access,
            ComponentArtifactRepository components, PublishedArtifactLoader artifacts, RuntimeCompiler compiler,
            IrReferenceValidationService references, RegistryClusterSyncPublisherPort registry, com.yicore.engine.flow.FlowRegressionService regressions, com.yicore.engine.runtime.registry.ReleaseDependencies releases, com.yicore.engine.flow.FlowDraftService rules, com.yicore.engine.flow.FlowSimulation simulation) {
        this.jdbc = jdbc; this.json = json; this.access = access; this.components = components;
        this.artifacts = artifacts; this.compiler = compiler; this.references = references; this.registry = registry;
        this.regressions = regressions;
        this.releases = releases; this.rules = rules; this.simulation = simulation;
    }

    public PageResult<PublicView> catalog(String keyword, int current) { return catalog(keyword, null, current); }
    public PageResult<PublicView> catalog(String keyword, String category, int current) {
        var args = new ArrayList<Object>(); args.add(text(keyword));
        String where = " FROM yc_component c JOIN yc_component_version v ON v.component_id = c.id "
                + "AND v.version_no = c.published_version_no WHERE c.del_flag = '0' AND c.enabled = 1 "
                + "AND v.status = 'PUBLISHED' AND LOCATE(?, v.component_name) > 0";
        if (!text(category).isEmpty()) { where += " AND c.category = ?"; args.add(text(category)); }
        where += scope("component:read", args);
        int page = Math.max(1, current);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        args.add(30); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT c.id, c.component_code, v.*" + where + " ORDER BY c.id DESC LIMIT ? OFFSET ?",
                (rs, index) -> publicView(rs), args.toArray());
        var permissions = access.permissions(Type.COMPONENT, rows.stream().map(PublicView::id).toList());
        return PageResult.of(rows.stream().map(row -> withPermissions(row, permissions.get(row.id()))).toList(), total, page, 30);
    }

    public List<PublicView> versions(long id) {
        access.require(Type.COMPONENT, id, "component:read");
        var permissions = access.permissions(Type.COMPONENT, List.of(id)).get(Long.toString(id));
        return jdbc.query("""
                SELECT c.id, c.component_code, v.* FROM yc_component c JOIN yc_component_version v ON v.component_id = c.id
                WHERE c.id = ? AND c.del_flag = '0' AND c.enabled = 1 AND v.status = 'PUBLISHED' ORDER BY v.version_no DESC
                """, (rs, index) -> withPermissions(publicView(rs), permissions), id);
    }

    public List<FlowReference> references(long id, int version) {
        access.require(Type.COMPONENT, id, "component:implementation:read");
        if (version <= 0) throw new BizException(400, "组件版本号必须为正数");
        record Component(String code, long tenantId) { }
        record Candidate(long id, String code, String name, int version, String source) { }
        var components = jdbc.query("SELECT c.component_code, c.tenant_id FROM yc_component c "
                        + "JOIN yc_component_version v ON v.component_id = c.id WHERE c.id = ? AND v.version_no = ? AND c.del_flag = '0'",
                (r, i) -> new Component(r.getString(1), r.getLong(2)), id, version);
        if (components.isEmpty()) throw new BizException(404, "组件版本不存在");
        Component component = components.getFirst();
        var candidates = jdbc.query("""
                SELECT DISTINCT d.id, d.chain_code, d.display_name, r.version_no, r.source
                FROM yc_ref_index r
                JOIN yc_chain_draft d ON d.id = r.chain_id AND d.owner_component_id IS NULL
                JOIN yc_chain c ON c.id = d.id AND c.del_flag = '0'
                WHERE r.ref_type = 'COMPONENT_REF' AND r.ref_key = ? AND r.source IN ('DRAFT', 'VERSION')
                    AND d.tenant_id = ?
                ORDER BY d.chain_code, r.source, r.version_no DESC
                """, (r, i) -> new Candidate(r.getLong(1), r.getString(2), r.getString(3), r.getInt(4), r.getString(5)),
                component.code() + "@" + version, component.tenantId());
        var result = new ArrayList<FlowReference>();
        for (Candidate row : candidates) {
            if (access.allowsCurrent(Type.FLOW, row.id(), "flow:read")) {
                result.add(new FlowReference(row.code(), row.name(), row.version() == 0 ? null : row.version(), row.source()));
            }
        }
        return List.copyOf(result);
    }

    public PublicView contract(String code, int version) {
        access.requireByCode(Type.COMPONENT, code, "component:read");
        var rows = jdbc.query("""
                SELECT c.id, c.component_code, v.* FROM yc_component c JOIN yc_component_version v ON v.component_id = c.id
                WHERE c.component_code = ? AND v.version_no = ? AND c.del_flag = '0' AND c.enabled = 1 AND v.status IN ('PUBLISHED', 'RETIRED')
                """, (rs, index) -> publicView(rs), code, version);
        if (rows.isEmpty()) throw new BizException(404, "组件版本不可用");
        var row = rows.getFirst();
        return withPermissions(row, access.permissions(Type.COMPONENT, List.of(row.id())).get(row.id()));
    }

    public PageResult<DraftView> drafts(String keyword, int current) { return drafts(keyword, null, current); }
    public PageResult<DraftView> drafts(String keyword, String category, int current) {
        var args = new ArrayList<Object>(); args.add(text(keyword));
        String where = " FROM yc_component c LEFT JOIN yc_component_version v ON v.component_id = c.id AND v.version_no = c.published_version_no"
                + " WHERE c.del_flag = '0' AND LOCATE(?, c.component_name) > 0";
        if (!text(category).isEmpty()) { where += " AND c.category = ?"; args.add(text(category)); }
        where += scope("component:implementation:read", args);
        int page = Math.max(1, current);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        args.add(30); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT c.*, v.implementation_version_no AS published_rule_version" + where + " ORDER BY c.id DESC LIMIT ? OFFSET ?",
                (r, index) -> new DraftRow(r.getString("id"), r.getLong("revision"), r.getString("component_code"),
                        r.getString("component_name"), r.getString("description"), r.getString("category"),
                        r.getObject("published_version_no", Integer.class), r.getObject("published_rule_version", Integer.class)), args.toArray());
        var ids = rows.stream().map(DraftRow::id).toList();
        var documents = rules.componentDrafts(ids);
        var permissions = access.permissions(Type.COMPONENT, ids);
        return PageResult.of(rows.stream().map(row -> row.view(documents.get(row.id()), permissions.get(row.id()))).toList(), total, page, 30);
    }

    private record DraftRow(String id, long revision, String code, String name, String description, String category,
                            Integer publishedVersion, Integer publishedRuleVersion) {
        DraftView view(com.yicore.engine.flow.FlowModels.Draft document, Set<String> permissions) {
            if (document == null) throw new BizException(403, "组件规则不存在或没有访问权限");
            return new DraftView(id, revision, new DraftRequest(code, name, description, category, document.document(), revision),
                    publishedVersion, permissions, new RuleState(document.revision(), document.documentHash(),
                    document.validation(), document.diagnostics(), publishedRuleVersion));
        }
    }

    public DraftView draft(long id) {
        access.require(Type.COMPONENT, id, "component:implementation:read");
        var row = requireDraft(id, false);
        return new DraftView(row.id(), row.revision(), row.draft(), row.publishedVersion(),
                access.permissions(Type.COMPONENT, List.of(id)).get(Long.toString(id)), row.rules());
    }

    @Transactional
    public String save(Long id, DraftRequest request) {
        return saveInTenant(id, request, id == null ? com.yicore.common.security.TenantGuard.current() : access.tenantId(Type.COMPONENT, id));
    }

    @Transactional
    public String saveInTenant(Long id, DraftRequest request, long tenant) {
        PermissionGuard.require("component:edit"); PermissionGuard.require("component:implementation:read");
        com.yicore.common.security.TenantGuard.require(tenant);
        if (request.document() == null) throw invalid("请配置组件内部规则");
        String input = schemaJson(request.document().inputSchema()), output = schemaJson(request.document().outputSchema());
        try {
            new com.yicore.runtime.compile.ComponentInvocation(request.code(), "1",
                    new FieldSchema(request.document().inputSchema()), new FieldSchema(request.document().outputSchema()));
        } catch (IllegalArgumentException failure) { throw invalid("公开字段名不能含点号，请使用嵌套对象"); }
        long componentId = id == null ? IdUtil.getSnowflakeNextId() : id;
        if (id == null) {
            PermissionGuard.require("component:read");
            try {
                jdbc.update("""
                        INSERT INTO yc_component(id, component_code, component_name, description, category, input_schema_json,
                            output_schema_json, create_by, tenant_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, componentId, request.code(), request.name().trim(), text(request.description()), text(request.category()),
                        input, output, PermissionGuard.requireUser().getUserId(), tenant);
            } catch (DuplicateKeyException failure) { throw invalid("组件编码已存在"); }
            access.recordOwner(Type.COMPONENT, componentId, tenant);
            rules.createForComponent(componentId, new com.yicore.engine.flow.FlowModels.SaveRequest(request.name(), null, request.document()), tenant);
        } else {
            access.require(Type.COMPONENT, id, "component:edit");
            if (!Objects.equals(tenant, access.tenantId(Type.COMPONENT, id))) throw invalid("不能在规则编辑中更改组件租户");
            var existing = requireDraft(id, true);
            if (!existing.draft().code().equals(request.code())) throw invalid("组件编码不可修改");
            checkRevision(existing, request.revision());
            rules.saveForComponent(id, new com.yicore.engine.flow.FlowModels.SaveRequest(request.name(), existing.rules().revision(), request.document()));
            if (jdbc.update("""
                    UPDATE yc_component SET component_name = ?, description = ?, category = ?, input_schema_json = ?, output_schema_json = ?,
                        implementation_chain_id = NULL, implementation_version_no = NULL, implementation_hash = NULL, revision = revision + 1,
                        update_time = CURRENT_TIMESTAMP WHERE id = ? AND revision = ?
                    """, request.name().trim(), text(request.description()), text(request.category()), input, output, id, request.revision()) != 1) throw conflict();
        }
        audit("component:save", componentId, Map.of("revision", id == null ? 1 : request.revision() + 1));
        return Long.toString(componentId);
    }

    @Transactional
    public com.yicore.engine.flow.FlowModels.Validation validate(long id, long revision) {
        access.require(Type.COMPONENT, id, "component:edit");
        var current = requireDraft(id, true); checkRevision(current, revision);
        var receipt = rules.validateForComponent(id, current.rules().revision());
        if (receipt.success()) jdbc.update("UPDATE yc_component SET implementation_chain_id = ?, implementation_version_no = ?, implementation_hash = ? WHERE id = ?",
                id, receipt.version(), receipt.compiledHash(), id);
        else jdbc.update("UPDATE yc_component SET implementation_chain_id = NULL, implementation_version_no = NULL, implementation_hash = NULL WHERE id = ?", id);
        return receipt;
    }

    public com.yicore.engine.flow.FlowModels.PreviewResult preview(long id, com.yicore.engine.flow.FlowModels.PreviewRequest request) {
        rules.requireComponent(id, "component:edit");
        var draft = rules.componentDraft(id);
        if (draft.revision() != request.revision() || !Objects.equals(draft.documentHash(), request.documentHash())) throw conflict();
        var result = simulation.run(draft.document(), draft.code(), draft.name(), request, true, Long.MAX_VALUE, true);
        audit("component:preview", id, Map.of("revision", draft.revision(), "success", result.success()));
        return result;
    }

    @Transactional
    public long restore(long id, int version, long revision) {
        access.require(Type.COMPONENT, id, "component:edit");
        var current = draft(id); checkRevision(current, revision); var draft = current.draft();
        save(id, new DraftRequest(draft.code(), draft.name(), draft.description(), draft.category(), rules.componentVersion(id, version), revision));
        return revision + 1;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public Publication publish(long id, PublishRequest request) {
        var prepared = preparePublication(id, request);
        return publicationTransaction.execute(status -> {
            try (var identity = access.lockPublicationAuthorization()) {
                releases.lockForPublication(prepared.compiled());
                return publishChecked(id, request, prepared);
            }
        });
    }

    /** 仅发布当前提取事务中新建的组件。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Publication createPublishedInTenant(DraftRequest draft, long tenant) {
        long id = Long.parseLong(saveInTenant(null, draft, tenant));
        var receipt = validate(id, 1);
        if (!receipt.success()) throw invalid("组件规则校验失败，原流程保持不变");
        var request = new PublishRequest(1, receipt.compiledHash());
        return publishChecked(id, request, preparePublication(id, request));
    }

    private record PreparedPublication(DraftView draft, com.yicore.engine.runtime.registry.PublishedChainArtifact implementation,
            com.yicore.runtime.compile.CompiledChain compiled, com.yicore.engine.flow.FlowRegressionService.PublicationCheck regressions,
            String dependencies) { }

    private PreparedPublication preparePublication(long id, PublishRequest request) {
        rules.requireComponent(id, "component:publish");
        var current = requireDraft(id, false); checkRevision(current, request.revision());
        var receipt = current.rules().validation();
        if (receipt == null || !receipt.success() || !Objects.equals(receipt.compiledHash(), request.implementationHash())) throw conflict();
        access.sameTenant(Type.COMPONENT, id, Type.FLOW, id);
        var implementation = artifacts.loadChain("component_" + id, receipt.version(), receipt.compiledHash());
        if (implementation == null) throw invalid("组件规则版本不可用");
        access.requireDraft(implementation.document().chain().root());
        access.requireTenantReferences(access.tenantId(Type.COMPONENT, id), implementation.document().chain().root());
        var issues = new ArrayList<ValidateIssue>(); references.validate(implementation.document(), issues);
        if (issues.stream().anyMatch(issue -> "ERROR".equals(issue.getSeverity()))) throw invalid("组件内部规则存在校验错误，请处理后重新发布");
        var compiled = compiler.compile(implementation.document()); releases.requireExecutable(compiled);
        if (!compiled.semanticHash().equals(receipt.compiledHash())) throw invalid("组件规则哈希不匹配，请重新校验");
        var checked = regressions.checkVersion(id, receipt.version());
        return new PreparedPublication(current, implementation, compiled, checked, json.valueToTree(releases.describe(compiled)).toString());
    }

    private Publication publishChecked(long id, PublishRequest request, PreparedPublication prepared) {
        rules.requireComponent(id, "component:publish");
        var current = requireDraft(id, true); checkRevision(current, request.revision());
        regressions.requireUnchanged(prepared.regressions());
        if (!Objects.equals(current.rules().validation(), prepared.draft().rules().validation())) throw conflict();
        access.sameTenant(Type.COMPONENT, id, Type.FLOW, id);
        access.requireDraft(prepared.implementation().document().chain().root());
        access.requireTenantReferences(access.tenantId(Type.COMPONENT, id), prepared.implementation().document().chain().root());
        releases.requireExecutable(prepared.compiled());
        references.requirePublicationReferences(prepared.implementation().document());
        var compiled = prepared.compiled();
        int version = jdbc.queryForObject("SELECT next_version_no FROM yc_component WHERE id = ?", Integer.class, id);
        jdbc.update("""
                INSERT INTO yc_component_version(component_id, version_no, component_name, description, category,
                    input_schema_json, output_schema_json, implementation_chain_id, implementation_version_no, implementation_hash, published_by, dependencies_json)
                SELECT id, ?, component_name, description, category, input_schema_json, output_schema_json,
                    implementation_chain_id, implementation_version_no, implementation_hash, ?, ? FROM yc_component WHERE id = ?
                """, version, PermissionGuard.requireUser().getUserId(), prepared.dependencies(), id);
        jdbc.update("UPDATE yc_component SET published_version_no = ?, next_version_no = ?, revision = revision + 1, update_time = CURRENT_TIMESTAMP WHERE id = ?", version, version + 1, id);
        audit("component:publish", id, Map.of("version", version, "implementationHash", compiled.semanticHash()));
        registry.publishAfterCommit(RegistryResourceType.COMPONENT, RegistrySyncAction.PUBLISH, current.draft().code(), Integer.toString(version), compiled.semanticHash(), request.revision() + 1);
        return new Publication(Long.toString(id), version, request.revision() + 1);
    }

    private String scope(String permission, List<Object> args) {
        return access.sqlScope(Type.COMPONENT, "c", permission, args);
    }

    private DraftView requireDraft(long id, boolean lock) {
        var rows = jdbc.query("SELECT * FROM yc_component WHERE id = ? AND del_flag = '0'" + (lock ? " FOR UPDATE" : ""),
                (rs, index) -> draftView(rs), id);
        if (rows.isEmpty()) throw new BizException(403, "组件不存在或没有访问权限");
        return rows.getFirst();
    }
    private DraftView draftView(ResultSet row) throws SQLException {
        var document = rules.componentDraft(row.getLong("id"));
        var published = jdbc.queryForList("SELECT implementation_version_no FROM yc_component_version WHERE component_id = ? AND version_no = ?",
                Integer.class, row.getLong("id"), row.getObject("published_version_no", Integer.class));
        var draft = new DraftRequest(row.getString("component_code"), row.getString("component_name"), row.getString("description"),
                row.getString("category"), document.document(), row.getLong("revision"));
        return new DraftView(row.getString("id"), row.getLong("revision"), draft, row.getObject("published_version_no", Integer.class), Set.of(),
                new RuleState(document.revision(), document.documentHash(), document.validation(), document.diagnostics(), published.isEmpty() ? null : published.getFirst()));
    }
    private PublicView publicView(ResultSet row) throws SQLException {
        return new PublicView(row.getString("id"), row.getString("component_code"), row.getString("component_name"), row.getString("description"),
                row.getString("category"), row.getInt("version_no"), components.schema(row.getString("input_schema_json")),
                components.schema(row.getString("output_schema_json")), Set.of());
    }
    private static PublicView withPermissions(PublicView row, Set<String> permissions) {
        return new PublicView(row.id(), row.code(), row.name(), row.description(), row.category(), row.version(), row.inputSchema(), row.outputSchema(), permissions);
    }
    private String schemaJson(Map<String, Object> definition) {
        try {
            var schema = new FieldSchema(definition);
            if (!schema.isObject()) throw invalid("组件输入输出必须为对象");
            String text = json.writeValueAsString(schema.definition());
            if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 262144) throw invalid("字段契约超过大小限制");
            return text;
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException failure) { throw invalid("字段契约无效：" + failure.getMessage()); }
    }
    private void audit(String action, long id, Map<String, Object> detail) {
        try {
            var actor = PermissionGuard.requireUser();
            jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, 'COMPONENT', ?, ?, ?)",
                    actor.getUserId(), actor.getUserName(), action, Long.toString(id), json.writeValueAsString(detail), access.tenantId(Type.COMPONENT, id));
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw new IllegalStateException(failure); }
    }
    private static void checkRevision(DraftView current, Long expected) { if (!Objects.equals(current.revision(), expected)) throw conflict(); }
    private static BizException conflict() { return new BizException(409, "组件已被修改，请刷新后重试"); }
    private static BizException invalid(String message) { return new BizException(400, message); }
    private static String text(String value) { return value == null ? "" : value.trim(); }
}
