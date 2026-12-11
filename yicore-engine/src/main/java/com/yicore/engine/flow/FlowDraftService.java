/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.web.PageResult;
import com.yicore.engine.authoring.IrReferenceIndexProjector;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.validate.IrPlatformValidationService;
import com.yicore.engine.version.YcChainPublishService;
import com.yicore.runtime.ir.IrCodec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import static com.yicore.engine.flow.FlowModels.*;

@Service
public class FlowDraftService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final FlowDocumentCompiler compiler;
    private final ResourceAccessService access;
    private final YcChainMapper chains;
    private final YcChainVersionMapper versions;
    private final IrReferenceIndexProjector references;
    private final IrPlatformValidationService validation;
    private final YcChainPublishService publisher;

    public FlowDraftService(JdbcTemplate jdbc, ObjectMapper json, FlowDocumentCompiler compiler, ResourceAccessService access,
            YcChainMapper chains, YcChainVersionMapper versions, IrReferenceIndexProjector references,
            IrPlatformValidationService validation, YcChainPublishService publisher) {
        this.jdbc = jdbc; this.json = json; this.compiler = compiler; this.access = access; this.chains = chains;
        this.versions = versions; this.references = references; this.validation = validation; this.publisher = publisher;
    }

    public PageResult<Summary> list(String keyword, int current) {
        var scope = access.queryScope(Type.FLOW, "flow:read");
        var args = new ArrayList<Object>(); args.add(keyword == null ? "" : keyword.trim());
        String where = " FROM yc_chain_draft d LEFT JOIN yc_chain c ON c.id = d.id WHERE d.owner_component_id IS NULL AND (c.id IS NULL OR c.del_flag = '0') AND LOCATE(?, d.display_name) > 0";
        where += access.sqlScope(Type.FLOW, "d", "flow:read", args);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        int page = Math.max(1, current); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT d.id, d.chain_code, d.display_name, d.revision, c.published_version_no" + where + " ORDER BY d.update_time DESC, d.id DESC LIMIT 30 OFFSET ?",
                (rs, i) -> new Summary(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getObject(5, Integer.class), Set.of()), args.toArray());
        var permissions = access.permissions(Type.FLOW, rows.stream().map(Summary::id).toList());
        return PageResult.of(rows.stream().map(r -> new Summary(r.id(), r.code(), r.name(), r.revision(), r.publishedVersion(), permissions.get(r.id()))).toList(), total, page, 30);
    }

    public Draft get(long id) {
        access.require(Type.FLOW, id, "flow:read");
        var row = read(id, false);
        return new Draft(row.id(), row.code(), row.name(), row.revision(), row.documentHash(), row.document(), row.diagnostics(), row.validation(),
                row.publishedVersion(), access.permissions(Type.FLOW, List.of(id)).get(Long.toString(id)));
    }

    @Transactional
    public String create(SaveRequest request) {
        return createInTenant(request, com.yicore.common.security.TenantGuard.current());
    }

    @Transactional
    public String createInTenant(SaveRequest request, long tenant) {
        com.yicore.common.security.TenantGuard.require(tenant);
        access.requireOperation("flow:create"); access.requireOperation("flow:read");
        String name = name(request.name()), document = document(request.document());
        long id = IdUtil.getSnowflakeNextId();
        jdbc.update("INSERT INTO yc_chain_draft(id, chain_code, display_name, document_json, document_hash, create_by) VALUES (?, ?, ?, ?, ?, ?)",
                id, "flow_" + id, name, document, hash(name, document), PermissionGuard.requireUser().getUserId());
        access.recordOwner(Type.FLOW, id, tenant); audit("flow:create", id, Map.of("revision", 1));
        return Long.toString(id);
    }

    @Transactional
    public long save(long id, SaveRequest request) {
        access.require(Type.FLOW, id, "flow:edit");
        return saveDocument(id, request);
    }

    private long saveDocument(long id, SaveRequest request) {
        String name = name(request.name()), document = document(request.document());
        Draft row = read(id, true); revision(row, request.revision());
        jdbc.update("""
                UPDATE yc_chain_draft SET display_name = ?, document_json = ?, document_hash = ?, revision = revision + 1,
                  diagnostics_json = NULL, validated_revision = NULL, validated_version_no = NULL, validated_hash = NULL, update_time = NOW()
                WHERE id = ? AND revision = ?
                """, name, document, hash(name, document), id, row.revision());
        audit("flow:save", id, Map.of("revision", row.revision() + 1));
        return row.revision() + 1;
    }

    @Transactional
    public Validation validate(long id, long revision) {
        access.require(Type.FLOW, id, "flow:validate");
        return validateDocument(id, revision, false);
    }

    private Validation validateDocument(long id, long revision, boolean componentRules) {
        Draft row = read(id, true); revision(row, revision);
        YcChain chain = chains.selectByIdForUpdate(id);
        int version = chain == null ? 1 : chain.getDraftVersionNo() + 1;
        FlowDocumentCompiler.Compilation compiled;
        try { compiled = componentRules ? compiler.compileComponent(row.document(), row.code(), row.name(), version) : compiler.compile(row.document(), row.code(), row.name(), version); }
        catch (FlowDocumentCompiler.InvalidDocument failure) {
            return invalid(id, row, List.of(failure.diagnostic()));
        }
        access.requireDraft(compiled.ir().chain().root());
        access.requireTenantReferences(access.tenantId(Type.FLOW, id), compiled.ir().chain().root());
        String ir = IrCodec.shared().encode(compiled.ir()), actor = PermissionGuard.requireUser().getUserName();
        var executable = new YcChainVersion(); executable.setId(IdUtil.getSnowflakeNextId()); executable.setChainId(id); executable.setVersionNo(version);
        executable.setAction("SAVE_DRAFT"); executable.setIrJson(ir); executable.setIrSchemaVersion(compiled.ir().schemaVersion());
        executable.setCompiledHash(compiled.compiledHash()); executable.setCreateBy(actor); executable.setCreateTime(new Date());
        versions.insert(executable);
        if (chain == null) {
            chain = new YcChain(); chain.setId(id); chain.setChainName(row.code()); chain.setRegistryRevision(0L);
            chain.setTenantId(access.tenantId(Type.FLOW, id)); chain.setEnable(1); chain.setVersion(1); chain.setCreateBy(actor); chain.setCreateTime(new Date()); chain.setDelFlag("0");
        } else chain.setVersion(chain.getVersion() + 1);
        chain.setChainDesc(row.name()); chain.setIrJson(ir); chain.setIrSchemaVersion(compiled.ir().schemaVersion()); chain.setCompiledHash(compiled.compiledHash());
        chain.setDraftVersionNo(version); chain.setPublishStatus(chain.getPublishedVersionNo() == null ? "DRAFT_ONLY" : "DIRTY");
        chain.setUpdateBy(actor); chain.setUpdateTime(new Date());
        if (version == 1) chains.insert(chain); else chains.updateById(chain);
        references.projectVersionIndex(id, row.code(), version, compiled.ir()); references.rebuildDraftIndex(id, row.code(), compiled.ir());
        jdbc.update("""
                INSERT INTO yc_flow_version(chain_id, version_no, draft_revision, display_name, document_json, document_hash,
                    compiler_version, compiled_hash, node_map_json, dependencies_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, version, row.revision(), row.name(), write(row.document()), row.documentHash(), FlowDocumentCompiler.VERSION,
                compiled.compiledHash(), write(compiled.nodeMap()), write(compiled.dependencies()));
        var receipt = componentRules ? validation.validateComponent(id, version, compiled.compiledHash(), actor)
                : validation.validate(id, version, compiled.compiledHash(), actor);
        if (!receipt.success()) {
            var errors = receipt.issues().stream().filter(issue -> "ERROR".equals(issue.getSeverity())).map(issue -> new FlowDiagnostic(issue.getCode(),
                    issue.getNodeId() == null ? null : compiled.nodeMap().get(issue.getNodeId()), null, "依赖或运行结构校验失败，请检查节点配置及授权")).toList();
            return invalid(id, row, errors);
        }
        jdbc.update("UPDATE yc_chain_draft SET validated_revision = revision, validated_version_no = ?, validated_hash = ?, diagnostics_json = '[]' WHERE id = ?",
                version, compiled.compiledHash(), id);
        audit("flow:validate", id, Map.of("revision", row.revision(), "version", version));
        return new Validation(row.revision(), row.documentHash(), version, compiled.compiledHash(), true, List.of());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public void publish(long id, PublishRequest request) {
        access.require(Type.FLOW, id, "flow:publish");
        Draft row = read(id, false); revision(row, request.revision()); var receipt = row.validation();
        if (receipt == null || !Objects.equals(row.documentHash(), request.documentHash()) || !Objects.equals(receipt.version(), request.version())
                || !Objects.equals(receipt.compiledHash(), request.compiledHash())) throw conflict();
        publisher.publish(id, request.version(), request.compiledHash());
    }

    public List<Version> versions(long id) {
        access.require(Type.FLOW, id, "flow:read"); read(id, false);
        return documentVersions(id);
    }

    public FlowVersionDiff.Result diff(long id, int baseVersion, int targetVersion) {
        access.require(Type.FLOW, id, "flow:read"); read(id, false);
        return compareVersionDocuments(id, baseVersion, targetVersion);
    }

    public FlowVersionDiff.Result componentDiff(long id, int baseVersion, int targetVersion) {
        requireComponent(id, "component:implementation:read");
        return compareVersionDocuments(id, baseVersion, targetVersion);
    }

    private FlowVersionDiff.Result compareVersionDocuments(long id, int baseVersion, int targetVersion) {
        if (baseVersion <= 0 || targetVersion <= 0) throw new BizException(400, "版本号必须为正数");
        var documents = jdbc.query("""
                SELECT f.version_no, f.document_json FROM yc_flow_version f
                JOIN yc_chain_version v ON v.chain_id = f.chain_id AND v.version_no = f.version_no
                    AND v.compiled_hash = f.compiled_hash
                WHERE f.chain_id = ? AND f.version_no IN (?, ?)
                    AND JSON_EXTRACT(v.validate_report_json, '$.passed') = true
                """, (r, i) -> Map.entry(r.getInt(1), parse(r.getString(2), FlowDocument.class)), id, baseVersion, targetVersion);
        var byVersion = new HashMap<Integer, FlowDocument>();
        documents.forEach(entry -> byVersion.put(entry.getKey(), entry.getValue()));
        FlowDocument base = byVersion.get(baseVersion), target = byVersion.get(targetVersion);
        if (base == null || target == null) throw new BizException(404, "指定的已校验流程版本不存在");
        return FlowVersionDiff.compare(baseVersion, targetVersion, base, target);
    }

    private List<Version> documentVersions(long id) {
        return jdbc.query("SELECT f.version_no, f.display_name, f.draft_revision, f.document_hash, f.compiler_version, f.compiled_hash FROM yc_flow_version f JOIN yc_chain_version v ON v.chain_id = f.chain_id AND v.version_no = f.version_no AND v.compiled_hash = f.compiled_hash WHERE f.chain_id = ? AND JSON_EXTRACT(v.validate_report_json, '$.passed') = true ORDER BY f.version_no DESC LIMIT 100",
                (r, i) -> new Version(r.getInt(1), r.getString(2), r.getLong(3), r.getString(4), r.getString(5), r.getString(6)), id);
    }

    public PublishedContract publishedContract(long id) {
        access.require(Type.FLOW, id, "flow:read");
        var rows = jdbc.query("""
                SELECT v.version_no, v.document_json FROM yc_flow_version v
                JOIN yc_chain c ON c.id = v.chain_id AND c.published_version_no = v.version_no
                WHERE c.id = ? AND c.del_flag = '0' AND c.enable = 1
                """, (r, i) -> {
            var document = parse(r.getString(2), FlowDocument.class);
            return new PublishedContract(r.getInt(1), document.inputSchema(), document.outputSchema());
        }, id);
        if (rows.isEmpty()) throw new BizException(404, "流程尚未发布或不可用");
        return rows.getFirst();
    }

    @Transactional
    public long restore(long id, int version, long revision) {
        access.require(Type.FLOW, id, "flow:edit");
        Draft row = read(id, true); revision(row, revision);
        var snapshots = jdbc.query("SELECT display_name, document_json FROM yc_flow_version WHERE chain_id = ? AND version_no = ?",
                (r, i) -> new SaveRequest(r.getString(1), revision, parse(r.getString(2), FlowDocument.class)), id, version);
        if (snapshots.isEmpty()) throw new BizException(404, "流程版本不存在");
        return save(id, snapshots.getFirst());
    }

    /** Component rules share document compilation and snapshots, but never flow permissions or publication. */
    @Transactional
    public void createForComponent(long id, SaveRequest request, long tenant) {
        access.require(Type.COMPONENT, id, "component:edit");
        com.yicore.common.security.TenantGuard.require(tenant);
        String name = name(request.name()), document = document(request.document());
        jdbc.update("""
                INSERT INTO yc_chain_draft(id, chain_code, display_name, document_json, document_hash, create_by, tenant_id, owner_component_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, "component_" + id, name, document, hash(name, document), PermissionGuard.requireUser().getUserId(), tenant, id);
    }

    public Draft componentDraft(long id) {
        requireComponent(id, "component:implementation:read");
        return read(id, false);
    }

    /** Loads one component page while retaining the private-rule ownership and access checks. */
    public Map<String, Draft> componentDrafts(Collection<String> componentIds) {
        if (componentIds.isEmpty()) return Map.of();
        var ids = componentIds.stream().distinct().toList();
        var args = new ArrayList<Object>(ids);
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        var rows = jdbc.query("SELECT d.*, (SELECT f.published_version_no FROM yc_chain f WHERE f.id = d.id) AS published_version_no "
                        + "FROM yc_chain_draft d JOIN yc_component c ON c.id = d.id AND d.owner_component_id = c.id "
                        + "WHERE c.del_flag = '0' AND d.id IN (" + placeholders + ") "
                        + "AND NOT EXISTS (SELECT 1 FROM yc_chain f WHERE f.id = d.id AND f.del_flag <> '0')"
                        + access.sqlScope(Type.COMPONENT, "c", "component:implementation:read", args),
                (r, i) -> draft(r), args.toArray());
        var result = new LinkedHashMap<String, Draft>();
        rows.forEach(row -> result.put(row.id(), row));
        return result;
    }

    @Transactional
    public long saveForComponent(long id, SaveRequest request) {
        requireComponent(id, "component:edit");
        return saveDocument(id, request);
    }

    @Transactional
    public Validation validateForComponent(long id, long revision) {
        requireComponent(id, "component:edit");
        return validateDocument(id, revision, true);
    }

    public List<Version> componentVersions(long id) {
        requireComponent(id, "component:implementation:read");
        return documentVersions(id);
    }

    public FlowDocument componentVersion(long id, int version) {
        requireComponent(id, "component:implementation:read");
        var rows = jdbc.queryForList("SELECT document_json FROM yc_flow_version WHERE chain_id = ? AND version_no = ?", String.class, id, version);
        if (rows.isEmpty()) throw new BizException(404, "组件规则版本不存在");
        return parse(rows.getFirst(), FlowDocument.class);
    }

    public void requireComponent(long id, String permission) {
        access.requireOwnedRules(id, permission);
    }

    private Draft read(long id, boolean lock) {
        // Always lock the authoring row before the executable row.
        var rows = jdbc.query("SELECT d.*, (SELECT c.published_version_no FROM yc_chain c WHERE c.id = d.id) AS published_version_no "
                        + "FROM yc_chain_draft d WHERE d.id = ? AND NOT EXISTS (SELECT 1 FROM yc_chain c WHERE c.id = d.id AND c.del_flag <> '0')" + (lock ? " FOR UPDATE" : ""),
                (r, i) -> draft(r), id);
        if (rows.isEmpty()) throw new BizException(404, "业务流程不存在"); return rows.getFirst();
    }
    private Draft draft(ResultSet r) throws SQLException {
        long revision = r.getLong("revision"); String hash = r.getString("document_hash");
        var diagnostics = parseDiagnostics(r.getString("diagnostics_json"));
        Validation valid = r.getObject("validated_revision") != null && r.getLong("validated_revision") == revision
                ? new Validation(revision, hash, r.getInt("validated_version_no"), r.getString("validated_hash"), true, List.of()) : null;
        return new Draft(r.getString("id"), r.getString("chain_code"), r.getString("display_name"), revision, hash,
                parse(r.getString("document_json"), FlowDocument.class), diagnostics, valid, r.getObject("published_version_no", Integer.class), Set.of());
    }
    private Validation invalid(long id, Draft row, List<FlowDiagnostic> diagnostics) {
        jdbc.update("UPDATE yc_chain_draft SET diagnostics_json = ?, validated_revision = NULL, validated_version_no = NULL, validated_hash = NULL WHERE id = ?", write(diagnostics), id);
        return new Validation(row.revision(), row.documentHash(), null, null, false, diagnostics);
    }
    private String document(FlowDocument document) {
        if (document == null) throw new BizException(400, "请提供业务画布");
        try { FlowProtocol.require(document); } catch (IllegalArgumentException invalid) { throw new BizException(400, invalid.getMessage()); }
        String text = write(document);
        if (text.getBytes(StandardCharsets.UTF_8).length > 1048576) throw new BizException(400, "画布超过 1 MB，请拆分为可复用组件"); return text;
    }
    private static String name(String name) {
        if (name == null || name.isBlank() || name.length() > 128) throw new BizException(400, "流程名称不能为空且最多 128 字"); return name.trim();
    }
    private static String hash(String name, String document) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((name + "\n" + document).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (java.io.IOException e) { throw new IllegalStateException(e); } }
    private <T> T parse(String text, Class<T> type) { try { return json.readValue(text, type); } catch (java.io.IOException e) { throw new IllegalStateException(e); } }
    private List<FlowDiagnostic> parseDiagnostics(String text) {
        try { return text == null ? List.of() : json.readValue(text, new TypeReference<List<FlowDiagnostic>>() { }); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
    private static void revision(Draft row, Long revision) { if (!Objects.equals(row.revision(), revision)) throw conflict(); }
    private static BizException conflict() { return new BizException(409, "流程已修改，请刷新并重新校验后重试"); }
    private void audit(String action, long id, Map<String, Object> detail) {
        var actor = PermissionGuard.requireUser();
        boolean component = jdbc.queryForObject("SELECT COUNT(*) FROM yc_chain_draft WHERE id = ? AND owner_component_id IS NOT NULL", Long.class, id) > 0;
        Type owner = component ? Type.COMPONENT : Type.FLOW;
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
                actor.getUserId(), actor.getUserName(), component ? action.replace("flow:", "component:rules:") : action, owner.name(), Long.toString(id), write(detail), access.tenantId(owner, id));
    }
}
