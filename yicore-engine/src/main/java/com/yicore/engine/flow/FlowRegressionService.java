/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.datasource.security.DataSourceConfigCipher;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.contract.FieldSchema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Encrypted fixtures share preview execution. Publication re-runs the exact immutable version. */
@Service
public class FlowRegressionService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ResourceAccessService access;
    private final FlowSimulation simulation;
    private final DataSourceConfigCipher cipher;
    public FlowRegressionService(JdbcTemplate jdbc, ObjectMapper json, ResourceAccessService access, FlowSimulation simulation, DataSourceConfigCipher cipher) {
        this.jdbc = jdbc; this.json = json; this.access = access; this.simulation = simulation; this.cipher = cipher;
    }
    public record Save(@NotBlank @Size(max = 128) String name, @NotNull @Valid FlowModels.PreviewRequest sample, @NotNull Map<String, Object> expected) { }
    public record Summary(String id, String name, long revision) { }
    public record CaseResult(String id, String name, boolean success, String message) { }
    public record Report(boolean success, List<CaseResult> cases) { }
    public record VersionCaseComparison(String id, String name, Boolean baselineMatchesExpected,
            Boolean candidateMatchesExpected, Boolean behaviorChanged, String status) { }
    public record VersionComparison(int baselineVersion, int candidateVersion, int caseCount,
            int behaviorChangedCount, boolean complete, List<VersionCaseComparison> cases) {
        public VersionComparison { cases = List.copyOf(cases); }
    }
    public record Fixture(String id, long revision, String ciphertext) { }
    public record PublicationCheck(long flowId, int version, long revision, String documentHash,
            List<Fixture> fixtures) {
        public PublicationCheck { fixtures = List.copyOf(fixtures); }
    }
    private record Snapshot(String code, String name, long revision, String hash, FlowDocument document, boolean componentRules) { }
    public List<Summary> list(long id) { return list(ResourceAccessService.Type.FLOW, id); }
    @Transactional public List<Summary> list(ResourceAccessService.Type owner, long id) {
        require(owner, id, false);
        return jdbc.query("SELECT id, case_name, revision FROM yc_flow_test_case WHERE flow_id = ? ORDER BY id", (r, i) -> new Summary(r.getString(1), r.getString(2), r.getLong(3)), id);
    }
    @Transactional public String save(long id, Save request) { return save(ResourceAccessService.Type.FLOW, id, request); }
    @Transactional public String save(ResourceAccessService.Type owner, long id, Save request) {
        require(owner, id, true);
        var draft = draft(id); requireCurrent(draft, request.sample());
        if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_flow_test_case WHERE flow_id = ?", Long.class, id) >= 10) throw new BizException(400, "每个流程最多保存 10 个回归样例");
        String text = write(request);
        if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1048576) throw new BizException(400, "回归样例不能超过 1 MiB");
        var result = evaluate("new", request, draft);
        if (!result.success()) throw new BizException(400, result.message());
        long caseId = IdUtil.getSnowflakeNextId();
        jdbc.update("INSERT INTO yc_flow_test_case(id, flow_id, case_name, payload_ciphertext, create_by) VALUES (?, ?, ?, ?, ?)", caseId, id, request.name().trim(), cipher.encrypt(text), PermissionGuard.requireUser().getUserId());
        audit(owner, id, "test:save", Map.of("caseId", Long.toString(caseId)));
        return Long.toString(caseId);
    }
    @Transactional public void delete(long id, long caseId, long revision) { delete(ResourceAccessService.Type.FLOW, id, caseId, revision); }
    @Transactional public void delete(ResourceAccessService.Type owner, long id, long caseId, long revision) {
        require(owner, id, true); draft(id);
        if (jdbc.update("DELETE FROM yc_flow_test_case WHERE id = ? AND flow_id = ? AND revision = ?", caseId, id, revision) != 1) throw new BizException(409, "样例不存在或已变化");
        audit(owner, id, "test:delete", Map.of("caseId", Long.toString(caseId)));
    }
    @Transactional public Report run(long id, long revision, String hash) { return run(ResourceAccessService.Type.FLOW, id, revision, hash); }
    @Transactional public Report run(ResourceAccessService.Type owner, long id, long revision, String hash) {
        require(owner, id, true);
        var snapshot = draft(id);
        if (snapshot.revision() != revision || !snapshot.hash().equals(hash)) throw new BizException(409, "草稿已变化，请保存并重新运行回归");
        return run(id, snapshot);
    }
    public VersionComparison compareVersions(long id, int baselineVersion, int candidateVersion) {
        return compareVersions(ResourceAccessService.Type.FLOW, id, baselineVersion, candidateVersion);
    }
    public VersionComparison compareVersions(ResourceAccessService.Type owner, long id, int baselineVersion, int candidateVersion) {
        require(owner, id, false);
        if (baselineVersion <= 0 || candidateVersion <= 0 || baselineVersion == candidateVersion)
            throw new BizException(400, "请选择两个不同的正数版本");
        boolean componentRules = owner == ResourceAccessService.Type.COMPONENT;
        Snapshot baseline = version(id, baselineVersion, componentRules), candidate = version(id, candidateVersion, componentRules);
        List<Fixture> saved = fixtures(id, false);
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        var results = new ArrayList<VersionCaseComparison>(saved.size());
        int changed = 0;
        boolean complete = true;
        for (int index = 0; index < saved.size(); index++) {
            Fixture fixture = saved.get(index);
            if (System.nanoTime() >= deadline) {
                complete = false;
                appendNotRun(saved, index, results);
                break;
            }
            Save sample = read(cipher.decrypt(fixture.ciphertext()), Save.class);
            var before = simulation.run(baseline.document(), baseline.code(), baseline.name(), sample.sample(), false, deadline, componentRules);
            if (timedOut(before)) {
                complete = false;
                results.add(new VersionCaseComparison(fixture.id(), sample.name(), null, null, null, "TIMED_OUT"));
                appendNotRun(saved, index + 1, results);
                break;
            }
            var after = simulation.run(candidate.document(), candidate.code(), candidate.name(), sample.sample(), false, deadline, componentRules);
            if (timedOut(after)) {
                complete = false;
                results.add(new VersionCaseComparison(fixture.id(), sample.name(), matchesExpected(before, sample, baseline), null, null, "TIMED_OUT"));
                appendNotRun(saved, index + 1, results);
                break;
            }
            boolean behaviorChanged = behaviorChanged(before, after);
            if (behaviorChanged) changed++;
            results.add(new VersionCaseComparison(fixture.id(), sample.name(), matchesExpected(before, sample, baseline),
                    matchesExpected(after, sample, candidate), behaviorChanged, "COMPARED"));
        }
        audit(owner, id, "test:compare_versions", Map.of(
                "baselineVersion", baselineVersion, "candidateVersion", candidateVersion,
                "caseCount", saved.size(), "comparedCount", results.stream().filter(row -> "COMPARED".equals(row.status())).count(),
                "behaviorChangedCount", changed, "complete", complete));
        return new VersionComparison(baselineVersion, candidateVersion, saved.size(), changed, complete, results);
    }

    /** Called by flow and business-component publication. */
    public PublicationCheck checkVersion(long id, int version) {
        var snapshots = jdbc.query("SELECT c.chain_name, v.display_name, v.draft_revision, v.document_hash, v.document_json, d.owner_component_id FROM yc_flow_version v JOIN yc_chain c ON c.id = v.chain_id JOIN yc_chain_draft d ON d.id = c.id WHERE v.chain_id = ? AND v.version_no = ?",
                (r, i) -> new Snapshot(r.getString(1), r.getString(2), r.getLong(3), r.getString(4), read(r.getString(5), FlowDocument.class), r.getObject(6) != null), id, version);
        if (snapshots.isEmpty()) throw new BizException(404, "业务流程版本不存在");
        var snapshot = snapshots.getFirst();
        var fixtures = fixtures(id, false);
        if (!run(id, snapshot, fixtures).success()) throw new BizException(400, "发布被回归样例阻止，请运行回归并处理失败项");
        return new PublicationCheck(id, version, snapshot.revision(), snapshot.hash(), fixtures);
    }
    /** 与样例写入使用同一草稿行锁，再读取并比较当前值。 */
    public void requireUnchanged(PublicationCheck checked) {
        Snapshot current;
        try { current = draft(checked.flowId(), true); }
        catch (org.springframework.dao.DataAccessException failure) {
            if (ResourceAccessService.isPublicationLockConflict(failure)) throw new BizException(409, "发布草稿正在修改，请稍后重新发布");
            throw failure;
        }
        if (current.revision() != checked.revision() || !Objects.equals(current.hash(), checked.documentHash())
                || !fixtures(checked.flowId(), true).equals(checked.fixtures()))
            throw new BizException(409, "发布期间草稿或回归样例已变化，请重新发布");
    }
    private List<Fixture> fixtures(long id, boolean lock) {
        return jdbc.query("SELECT id, revision, payload_ciphertext FROM yc_flow_test_case WHERE flow_id = ? ORDER BY id" + (lock ? " FOR UPDATE" : ""),
                (r, i) -> new Fixture(r.getString(1), r.getLong(2), r.getString(3)), id);
    }
    private void require(ResourceAccessService.Type owner, long id, boolean edit) {
        if (owner == ResourceAccessService.Type.COMPONENT) {
            access.requireOwnedRules(id, edit ? "component:edit" : "component:implementation:read");
        } else if (owner == ResourceAccessService.Type.FLOW) {
            access.require(owner, id, "flow:read");
            if (edit) { access.require(owner, id, "flow:edit"); access.require(owner, id, "flow:debug"); }
        } else throw new IllegalArgumentException("Unsupported document owner");
    }
    private Report run(long id, Snapshot snapshot) {
        return run(id, snapshot, fixtures(id, false));
    }
    private Report run(long id, Snapshot snapshot, List<Fixture> fixtures) {
        var results = new ArrayList<CaseResult>(); long started = System.nanoTime();
        for (var fixture : fixtures) {
            if (System.nanoTime() - started > java.util.concurrent.TimeUnit.SECONDS.toNanos(30)) { results.add(new CaseResult(fixture.id(), "回归样例", false, "整组回归超过 30 秒，请收紧样例规模")); break; }
            results.add(evaluate(fixture.id(), read(cipher.decrypt(fixture.ciphertext()), Save.class), snapshot, started + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)));
        }
        boolean success = results.stream().allMatch(CaseResult::success);
        audit(snapshot.componentRules() ? ResourceAccessService.Type.COMPONENT : ResourceAccessService.Type.FLOW, id, "test:run", Map.of("revision", snapshot.revision(), "caseCount", fixtures.size(), "success", success));
        return new Report(success, List.copyOf(results));
    }
    private CaseResult evaluate(String id, Save fixture, Snapshot snapshot) {
        return evaluate(id, fixture, snapshot, Long.MAX_VALUE);
    }
    private CaseResult evaluate(String id, Save fixture, Snapshot snapshot, long deadline) {
        try {
            Object expected = new FieldSchema(snapshot.document().outputSchema()).normalizeInput(fixture.expected());
            var result = simulation.run(snapshot.document(), snapshot.code(), snapshot.name(), fixture.sample(), false, deadline, snapshot.componentRules());
            boolean success = result.success() && FieldSchema.equalJson(expected, result.output());
            return new CaseResult(id, fixture.name(), success, success ? "公开输出与预期一致" : "执行失败或公开输出与预期不一致，请检查样例和节点配置");
        } catch (IllegalArgumentException failure) { return new CaseResult(id, fixture.name(), false, "样例不符合当前字段契约"); }
    }
    private Snapshot draft(long id) {
        return draft(id, false);
    }
    private Snapshot draft(long id, boolean nowait) {
        var rows = jdbc.query("SELECT chain_code, display_name, revision, document_hash, document_json, owner_component_id FROM yc_chain_draft WHERE id = ? FOR UPDATE" + (nowait ? " NOWAIT" : ""),
                (r, i) -> new Snapshot(r.getString(1), r.getString(2), r.getLong(3), r.getString(4), read(r.getString(5), FlowDocument.class), r.getObject(6) != null), id);
        if (rows.isEmpty()) throw new BizException(404, "业务流程不存在"); return rows.getFirst();
    }
    private Snapshot version(long id, int version, boolean componentRules) {
        var rows = jdbc.query("""
                SELECT c.chain_name, f.display_name, f.draft_revision, f.document_hash, f.document_json
                FROM yc_flow_version f JOIN yc_chain_version v
                    ON v.chain_id = f.chain_id AND v.version_no = f.version_no AND v.compiled_hash = f.compiled_hash
                JOIN yc_chain c ON c.id = f.chain_id AND c.del_flag = '0'
                JOIN yc_chain_draft d ON d.id = c.id
                WHERE f.chain_id = ? AND f.version_no = ?
                    AND JSON_EXTRACT(v.validate_report_json, '$.passed') = true
                    AND ((? = true AND d.owner_component_id IS NOT NULL) OR (? = false AND d.owner_component_id IS NULL))
                """, (r, i) -> new Snapshot(r.getString(1), r.getString(2), r.getLong(3), r.getString(4),
                read(r.getString(5), FlowDocument.class), componentRules), id, version, componentRules, componentRules);
        if (rows.isEmpty()) throw new BizException(404, "指定的已校验流程版本不存在");
        return rows.getFirst();
    }
    private static void appendNotRun(List<Fixture> fixtures, int start, List<VersionCaseComparison> results) {
        for (int index = start; index < fixtures.size(); index++) {
            Fixture fixture = fixtures.get(index);
            results.add(new VersionCaseComparison(fixture.id(), "回归样例", null, null, null, "NOT_RUN"));
        }
    }
    private static boolean matchesExpected(FlowModels.PreviewResult result, Save sample, Snapshot snapshot) {
        if (!result.success()) return false;
        try {
            Object expected = new FieldSchema(snapshot.document().outputSchema()).normalizeInput(sample.expected());
            return FieldSchema.equalJson(expected, result.output());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
    private static boolean behaviorChanged(FlowModels.PreviewResult before, FlowModels.PreviewResult after) {
        if (before.success() != after.success()) return true;
        if (before.success()) return !FieldSchema.equalJson(before.output(), after.output());
        return !Objects.equals(before.diagnostics(), after.diagnostics());
    }
    private static boolean timedOut(FlowModels.PreviewResult result) {
        return result.diagnostics().stream().anyMatch(diagnostic -> "REGRESSION_TIMEOUT".equals(diagnostic.code()));
    }
    private void requireCurrent(Snapshot snapshot, FlowModels.PreviewRequest request) {
        if (snapshot.revision() != request.revision() || !snapshot.hash().equals(request.documentHash())) throw new BizException(409, "草稿已变化，请重新运行样例");
    }
    private void audit(ResourceAccessService.Type owner, long id, String action, Map<String, Object> detail) {
        var actor = PermissionGuard.requireUser();
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, ?, ?, ?, ?)", actor.getUserId(), actor.getUserName(), owner.name().toLowerCase(java.util.Locale.ROOT) + ":" + action, owner.name(), Long.toString(id), write(detail), access.tenantId(owner, id));
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); } }
    private <T> T read(String value, Class<T> type) { try { return json.readValue(value, type); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); } }
}
