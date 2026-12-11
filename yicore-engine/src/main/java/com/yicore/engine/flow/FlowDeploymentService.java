/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistryResourceType;
import com.yicore.engine.cluster.RegistrySyncAction;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.security.ResourceAccessService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class FlowDeploymentService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ResourceAccessService access;
    private final RegistryClusterSyncPublisherPort registryPublisher;
    private final FlowReleasePackageService releasePackages;

    public FlowDeploymentService(JdbcTemplate jdbc, ObjectMapper json, ResourceAccessService access,
            RegistryClusterSyncPublisherPort registryPublisher, FlowReleasePackageService releasePackages) {
        this.jdbc = jdbc;
        this.json = json;
        this.access = access;
        this.registryPublisher = registryPublisher;
        this.releasePackages = releasePackages;
    }

    public record Environment(String code, String name, int sequence, Integer version, String hash,
            String packageHash, long revision) { }

    public record History(String id, String environmentCode, int version, String compiledHash, String packageHash,
            Integer previousVersion, String deployedBy, String deployedAt) { }

    public record PromotionRequest(String sourceEnvironment, String targetEnvironment, String packageHash,
            long expectedTargetRevision) { }

    public record RollbackRequest(String environmentCode, String historyId, long expectedTargetRevision) { }

    public List<Environment> deployments(long flowId) {
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:read");
        return jdbc.query("""
                SELECT e.environment_code, e.environment_name, e.sequence_no, d.version_no, d.compiled_hash,
                    d.package_hash, COALESCE(d.revision, 0)
                FROM yc_environment e
                LEFT JOIN yc_flow_deployment d ON d.environment_code = e.environment_code AND d.chain_id = ? AND d.deploy_status = 'DEPLOYED'
                WHERE e.enabled = 1 ORDER BY e.sequence_no
                """, (r, i) -> new Environment(r.getString(1), r.getString(2), r.getInt(3),
                r.getObject(4, Integer.class), r.getString(5), r.getString(6), r.getLong(7)), flowId);
    }

    public List<History> history(long flowId, String environmentCode) {
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:read");
        environmentSequence(environmentCode);
        return jdbc.query("""
                SELECT CAST(id AS CHAR), environment_code, version_no, compiled_hash, package_hash,
                    previous_version_no, deployed_by, DATE_FORMAT(deploy_time, '%Y-%m-%d %H:%i:%s')
                FROM yc_flow_deployment_history
                WHERE chain_id = ? AND environment_code = ?
                ORDER BY id DESC LIMIT 100
                """, (r, i) -> new History(r.getString(1), r.getString(2), r.getInt(3),
                r.getString(4), r.getString(5), r.getObject(6, Integer.class), r.getString(7), r.getString(8)),
                flowId, environmentCode);
    }

    public FlowReleasePackageService.ReleasePackage releasePackage(long flowId, String packageHash) {
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:read");
        return releasePackages.require(flowId, packageHash);
    }

    @Transactional(rollbackFor = Exception.class)
    public void promote(long flowId, PromotionRequest request) {
        if (request == null || request.expectedTargetRevision() < 0
                || !hash(request.packageHash())) throw new BizException(400, "晋级发布包或目标修订号无效");
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:deploy");
        var flow = jdbc.query("SELECT chain_name, tenant_id, enable, del_flag, registry_revision FROM yc_chain WHERE id = ? FOR UPDATE",
                (r, i) -> new Flow(r.getString(1), r.getLong(2), r.getInt(3), r.getString(4), r.getLong(5)), flowId);
        if (flow.isEmpty() || flow.getFirst().enabled() != 1 || !"0".equals(flow.getFirst().delFlag()))
            throw new BizException(404, "流程不存在或已停用");
        int sourceSequence = environmentSequence(request.sourceEnvironment());
        int targetSequence = environmentSequence(request.targetEnvironment());
        if (targetSequence != sourceSequence + 1) throw new BizException(400, "流程只能晋级到下一个逻辑环境");

        Deployment source = deployment(flowId, request.sourceEnvironment(), true);
        if (source == null || !source.packageHash().equals(request.packageHash()))
            throw new BizException(409, "来源环境发布包已变化，请刷新后重试");
        FlowReleasePackageService.ReleasePackage release = releasePackages.require(flowId, request.packageHash());
        if (source.version() != release.flowVersion() || !source.hash().equals(release.compiledHash()))
            throw new BizException(409, "来源环境与发布包内容不匹配");
        String versionHash = validatedVersionHash(flowId, release.flowVersion());
        if (!versionHash.equals(release.compiledHash())) throw new BizException(409, "晋级发布包流程哈希校验失败");
        requireEnvironmentConnections(flow.getFirst().tenantId(), request.targetEnvironment(), release.dependencies());

        Deployment target = deployment(flowId, request.targetEnvironment(), true);
        long actualRevision = target == null ? 0L : target.revision();
        if (actualRevision != request.expectedTargetRevision()) throw new BizException(409, "目标环境已被其他操作更新，请刷新后重试");
        recordDeployment(flowId, flow.getFirst(), request.targetEnvironment(), release.flowVersion(),
                release.compiledHash(), request.packageHash(), target, actualRevision + 1, "deploy");
    }

    @Transactional(rollbackFor = Exception.class)
    public void rollback(long flowId, RollbackRequest request) {
        if (request == null || request.historyId() == null
                || !request.historyId().matches("[1-9][0-9]{0,18}")
                || request.expectedTargetRevision() < 0)
            throw new BizException(400, "回滚记录或目标修订号无效");
        access.require(ResourceAccessService.Type.FLOW, flowId, "flow:deploy");
        var flow = jdbc.query("SELECT chain_name, tenant_id, enable, del_flag, registry_revision FROM yc_chain WHERE id = ? FOR UPDATE",
                (r, i) -> new Flow(r.getString(1), r.getLong(2), r.getInt(3), r.getString(4), r.getLong(5)), flowId);
        if (flow.isEmpty() || flow.getFirst().enabled() != 1 || !"0".equals(flow.getFirst().delFlag()))
            throw new BizException(404, "流程不存在或已停用");
        environmentSequence(request.environmentCode());
        long historyId;
        try { historyId = Long.parseLong(request.historyId()); }
        catch (NumberFormatException invalid) { throw new BizException(400, "回滚记录无效"); }
        var history = jdbc.query("""
                SELECT version_no, compiled_hash, package_hash
                FROM yc_flow_deployment_history
                WHERE id = ? AND chain_id = ? AND environment_code = ?
                FOR UPDATE
                """, (r, i) -> new Deployment(r.getInt(1), r.getString(2), r.getString(3), 0L),
                historyId, flowId, request.environmentCode());
        if (history.isEmpty()) throw new BizException(404, "目标环境的部署历史不存在");
        Deployment selected = history.getFirst();
        FlowReleasePackageService.ReleasePackage release = releasePackages.require(flowId, selected.packageHash());
        if (release.flowVersion() != selected.version() || !release.compiledHash().equals(selected.hash()))
            throw new BizException(409, "部署历史与发布包内容不匹配");
        String versionHash = validatedVersionHash(flowId, release.flowVersion());
        if (!versionHash.equals(selected.hash())) throw new BizException(409, "历史版本校验哈希不匹配");
        requireEnvironmentConnections(flow.getFirst().tenantId(), request.environmentCode(), release.dependencies());

        Deployment current = deployment(flowId, request.environmentCode(), true);
        long actualRevision = current == null ? 0L : current.revision();
        if (actualRevision != request.expectedTargetRevision())
            throw new BizException(409, "目标环境已被其他操作更新，请刷新后重试");
        if (current != null && current.version() == selected.version()
                && current.hash().equals(selected.hash()))
            throw new BizException(409, "该版本已是目标环境的当前版本");
        recordDeployment(flowId, flow.getFirst(), request.environmentCode(), selected.version(),
                selected.hash(), selected.packageHash(), current, actualRevision + 1, "rollback");
    }

    private void recordDeployment(long flowId, Flow flow, String environment, int version,
            String compiledHash, String packageHash, Deployment previous, long nextRevision, String operation) {
        var actor = PermissionGuard.requireUser();
        jdbc.update("""
                INSERT INTO yc_flow_deployment(chain_id, environment_code, version_no, compiled_hash, package_hash, revision, deployed_by, deploy_time)
                VALUES (?, ?, ?, ?, ?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE version_no = VALUES(version_no), compiled_hash = VALUES(compiled_hash),
                    package_hash = VALUES(package_hash), revision = VALUES(revision), deploy_status = 'DEPLOYED',
                    deployed_by = VALUES(deployed_by), deploy_time = NOW()
                """, flowId, environment, version, compiledHash, packageHash, nextRevision, actor.getUserName());
        jdbc.update("""
                INSERT INTO yc_flow_deployment_history(chain_id, environment_code, version_no, compiled_hash, package_hash,
                    previous_version_no, deployed_by, deploy_time)
                VALUES (?, ?, ?, ?, ?, ?, ?, NOW())
                """, flowId, environment, version, compiledHash, packageHash,
                previous == null ? null : previous.version(), actor.getUserName());
        Long tenantId = access.tenantId(ResourceAccessService.Type.FLOW, flowId);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("operation", operation);
        detail.put("environment", environment);
        detail.put("version", version);
        detail.put("compiledHash", compiledHash);
        detail.put("packageHash", packageHash);
        detail.put("previousVersion", previous == null ? null : previous.version());
        detail.put("revision", nextRevision);
        jdbc.update("""
                INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id)
                VALUES (?, ?, ?, 'FLOW', ?, ?, ?)
                """, actor.getUserId(), actor.getUserName(), "flow:" + operation,
                Long.toString(flowId), write(detail), tenantId);
        long governanceRevision = flow.registryRevision() + 1;
        if (jdbc.update("UPDATE yc_chain SET registry_revision = ? WHERE id = ? AND registry_revision = ?",
                governanceRevision, flowId, flow.registryRevision()) != 1)
            throw new BizException(409, "流程注册表修订号已变化，请重试");
        publishAfterCommit(flow.code(), version, compiledHash, governanceRevision);
    }

    private void publishAfterCommit(String code, int version, String compiledHash, long revision) {
        var event = new RegistrySyncEvent(RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH, code,
                Integer.toString(version), compiledHash, revision, null, Instant.now());
        registryPublisher.publishAfterCommit(event);
    }

    private int environmentSequence(String code) {
        if (code == null || !code.matches("[a-z][a-z0-9_-]{0,31}")) throw new BizException(400, "逻辑环境无效");
        var rows = jdbc.queryForList("SELECT sequence_no FROM yc_environment WHERE environment_code = ? AND enabled = 1", Integer.class, code);
        if (rows.size() != 1) throw new BizException(400, "逻辑环境不存在或已停用");
        return rows.getFirst();
    }

    private Deployment deployment(long flowId, String environment, boolean lock) {
        String sql = "SELECT version_no, compiled_hash, package_hash, revision FROM yc_flow_deployment WHERE chain_id = ? AND environment_code = ? AND deploy_status = 'DEPLOYED'" + (lock ? " FOR UPDATE" : "");
        var rows = jdbc.query(sql, (r, i) -> new Deployment(r.getInt(1), r.getString(2), r.getString(3), r.getLong(4)), flowId, environment);
        if (rows.size() > 1) throw new IllegalStateException("duplicate flow deployment");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private String validatedVersionHash(long flowId, int version) {
        var rows = jdbc.query("""
                SELECT f.compiled_hash, v.validate_report_json
                FROM yc_flow_version f JOIN yc_chain_version v ON v.chain_id = f.chain_id AND v.version_no = f.version_no AND v.compiled_hash = f.compiled_hash
                WHERE f.chain_id = ? AND f.version_no = ?
                """, (r, i) -> new Version(r.getString(1), r.getString(2)), flowId, version);
        if (rows.size() != 1) throw new BizException(404, "已校验流程版本不存在");
        try {
            JsonNode report = json.readTree(rows.getFirst().report());
            if (report == null || !report.path("passed").asBoolean(false)) throw new BizException(409, "流程版本未通过校验");
        } catch (java.io.IOException invalid) { throw new BizException(409, "流程版本校验记录无效"); }
        return rows.getFirst().hash();
    }

    private void requireEnvironmentConnections(long tenantId, String environment, List<Map<String, String>> dependencies) {
        try {
            for (Map<String, String> dependency : dependencies) {
                if (!"DATA_OPERATION".equals(dependency.get("kind"))) continue;
                String code = dependency.get("code");
                String opVersion = dependency.get("version");
                if (code == null || opVersion == null) throw new BizException(409, "流程依赖清单无效");
                var operationConnections = jdbc.query("""
                        SELECT v.connection_id
                        FROM yc_data_operation o
                        JOIN yc_data_operation_version v ON v.operation_id = o.id
                        WHERE o.operation_code = ? AND o.tenant_id = ? AND o.del_flag = '0' AND v.version_no = ?
                        """, (r, i) -> r.getObject(1, Long.class), code, tenantId, Integer.parseInt(opVersion));
                if (operationConnections.size() != 1) throw new BizException(409, "固定数据操作版本不存在：" + code);
                if (operationConnections.getFirst() == null) continue;
                Long sourceAvailable = jdbc.queryForObject("SELECT COUNT(*) FROM yc_connection WHERE id = ? AND tenant_id = ? AND enabled = 1 AND del_flag = '0'",
                        Long.class, operationConnections.getFirst(), tenantId);
                if (sourceAvailable == null || sourceAvailable != 1) throw new BizException(409, "数据操作源连接不可用：" + code);
                Long count = jdbc.queryForObject("""
                        SELECT COUNT(*)
                        FROM yc_data_operation o
                        JOIN yc_data_operation_version v ON v.operation_id = o.id AND v.version_no = ?
                        JOIN yc_environment_connection m ON m.source_connection_id = v.connection_id AND m.environment_code = ? AND m.tenant_id = ?
                        JOIN yc_connection source ON source.id = m.source_connection_id AND source.tenant_id = m.tenant_id
                            AND source.enabled = 1 AND source.del_flag = '0'
                        JOIN yc_connection target ON target.id = m.target_connection_id AND target.tenant_id = m.tenant_id
                            AND target.connector_type = source.connector_type AND target.enabled = 1 AND target.del_flag = '0'
                        WHERE o.operation_code = ? AND o.tenant_id = ? AND o.del_flag = '0'
                        """, Long.class, Integer.parseInt(opVersion), environment, tenantId, code, tenantId);
                if (count == null || count != 1) throw new BizException(409,
                        "目標環境缺少可用的数据连接绑定，数据操作：" + code);
            }
        } catch (NumberFormatException invalid) {
            throw new BizException(409, "流程依赖清单无效");
        }
    }

    private static boolean hash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
    private record Flow(String code, long tenantId, int enabled, String delFlag, long registryRevision) { }
    private record Deployment(int version, String hash, String packageHash, long revision) { }
    private record Version(String hash, String report) { }
}
