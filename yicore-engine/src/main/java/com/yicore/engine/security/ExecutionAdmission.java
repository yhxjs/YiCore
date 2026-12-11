/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.domain.po.YcJobTrigger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Rechecks durable service/user identities before execution; Runtime stays permission-agnostic. */
@Service
public class ExecutionAdmission {
    private final JdbcTemplate jdbc;
    private final ResourceAccessService access;
    private final TenantExecutionLeases leases;
    public ExecutionAdmission(JdbcTemplate jdbc, ResourceAccessService access, TenantExecutionLeases leases) {
        this.jdbc = jdbc; this.access = access; this.leases = leases;
    }
    public record Version(String version, String hash) { }
    public record Choice(String code, String name) { }
    public record Deployment(String version, String hash) { }
    public void requireTenant(String code, long tenant) { if (!Objects.equals(tenant, flowTenant(code))) throw new BizException(403, "请求身份与流程不属于同一租户"); }
    public void requireConsumer(String consumer, String code) {
        requireConsumer(consumer, code, "production");
    }
    public void requireConsumer(String consumer, String code, String environment) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM yc_interaction_consumer u
                JOIN yc_consumer_flow_grant g ON g.consumer_id = u.id
                JOIN yc_chain c ON c.id = g.chain_id
                WHERE u.consumer_code = ? AND u.enable = 1 AND u.del_flag = '0'
                  AND c.tenant_id = u.tenant_id AND EXISTS (SELECT 1 FROM yc_tenant t WHERE t.id = u.tenant_id AND t.enabled = 1)
                  AND c.chain_name = ? AND c.del_flag = '0' AND c.enable = 1
                  AND u.environment_code = ?
                """, Long.class, consumer, code, environment);
        if (count == null || count != 1) throw new BizException(403, "使用方未获准执行此流程或已停用");
    }
    /** Called inside the enqueue transaction so assignment cannot pass an uncommitted job. */
    public void lockFlowTenant(String code) {
        Long tenant = flowTenant(code);
        jdbc.queryForObject("SELECT id FROM yc_tenant WHERE id = ? AND enabled = 1 FOR SHARE", Long.class, tenant);
        Long current = jdbc.queryForObject("SELECT tenant_id FROM yc_chain WHERE chain_name = ? FOR SHARE", Long.class, code);
        if (!tenant.equals(current)) throw new BizException(409, "流程归属已变化，请重试");
    }
    public Version publishedVersion(String code) {
        var rows = jdbc.query("SELECT v.version_no, v.compiled_hash FROM yc_chain c JOIN yc_chain_version v ON v.chain_id = c.id AND v.version_no = c.published_version_no WHERE c.chain_name = ? AND c.del_flag = '0' AND c.enable = 1",
                (r, i) -> new Version(r.getString(1), r.getString(2)), code);
        if (rows.isEmpty()) throw new BizException(409, "流程尚未发布或已停用");
        return rows.getFirst();
    }

    public Deployment deployedVersion(String code, String environmentCode) {
        String environment = environmentCode == null || environmentCode.isBlank() ? "production" : environmentCode;
        var rows = jdbc.query("""
                SELECT d.version_no, d.compiled_hash
                FROM yc_flow_deployment d JOIN yc_chain c ON c.id = d.chain_id
                JOIN yc_environment e ON e.environment_code = d.environment_code AND e.enabled = 1
                WHERE c.chain_name = ? AND d.environment_code = ? AND d.deploy_status = 'DEPLOYED'
                    AND c.del_flag = '0' AND c.enable = 1
                """, (r, i) -> new Deployment(r.getString(1), r.getString(2)), code, environment);
        if (rows.size() != 1) throw new BizException(409, "流程尚未晋级到目标环境或已停用");
        return rows.getFirst();
    }
    public List<String> consumerFlows(long id) {
        return jdbc.queryForList("SELECT c.chain_name FROM yc_consumer_flow_grant g JOIN yc_chain c ON c.id = g.chain_id WHERE g.consumer_id = ? AND c.del_flag = '0' ORDER BY c.chain_name", String.class, id);
    }
    public List<Choice> choices(String search) {
        PermissionGuard.require("interaction:manage");
        var args = new ArrayList<Object>();
        String scope = access.sqlScope(ResourceAccessService.Type.FLOW, "c", "flow:execute", args);
        args.add("%" + com.yicore.engine.util.LikeKeywordEscapeUtil.escape(search == null ? "" : search.trim()) + "%");
        return jdbc.query("SELECT c.chain_name, d.display_name FROM yc_chain c JOIN yc_chain_draft d ON d.id = c.id WHERE c.del_flag = '0' AND c.enable = 1 AND c.published_version_no IS NOT NULL" + scope + " AND c.chain_name LIKE ? ORDER BY c.chain_name LIMIT 50",
                (r, i) -> new Choice(r.getString(1), r.getString(2)), args.toArray());
    }
    public void saveConsumerFlows(long id, List<String> codes) {
        if (codes == null) throw new BizException(400, "必须明确提供可执行流程列表，空列表表示未授权任何流程");
        PermissionGuard.require("interaction:manage");
        if (codes.size() > 200 || codes.stream().anyMatch(c -> c == null || c.isBlank() || c.length() > 128)) throw new BizException(400, "最多授权 200 个有效流程");
        access.require(ResourceAccessService.Type.CONSUMER, id, "interaction:manage");
        String environment = consumerEnvironment(id);
        var previous = new HashSet<>(consumerFlows(id));
        var next = new LinkedHashSet<>(codes);
        for (String code : next) {
            Long flowId = jdbc.queryForObject("SELECT id FROM yc_chain WHERE chain_name = ?", Long.class, code);
            access.sameTenant(ResourceAccessService.Type.CONSUMER, id, ResourceAccessService.Type.FLOW, flowId);
        }
        for (String code : next) {
            if (!previous.contains(code)) access.requireByCode(ResourceAccessService.Type.FLOW, code, "flow:execute");
            deployedVersion(code, environment);
        }
        for (String code : previous) if (!next.contains(code)) jdbc.update("DELETE g FROM yc_consumer_flow_grant g JOIN yc_chain c ON c.id = g.chain_id WHERE g.consumer_id = ? AND c.chain_name = ?", id, code);
        for (String code : next) if (!previous.contains(code)) jdbc.update("INSERT INTO yc_consumer_flow_grant(consumer_id, chain_id, granted_by) SELECT ?, id, ? FROM yc_chain WHERE chain_name = ? AND del_flag = '0'", id, PermissionGuard.requireUser().getUserId(), code);
        var actor = PermissionGuard.requireUser();
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, 'interaction:grant', 'CONSUMER', ?, ?, ?)", actor.getUserId(), actor.getUserName(), Long.toString(id), "{\"flowCount\":" + next.size() + "}", access.tenantId(ResourceAccessService.Type.CONSUMER, id));
    }
    public String consumerEnvironment(long id) {
        var rows = jdbc.queryForList("SELECT environment_code FROM yc_interaction_consumer WHERE id = ? AND del_flag = '0'", String.class, id);
        if (rows.size() != 1) throw new BizException(404, "使用方不存在");
        return rows.getFirst();
    }
    public YcJobTrigger scheduled(JobTriggerSpec request) {
        if (request == null || request.getTriggerId() == null || request.getTriggerId() <= 0) throw new BizException(403, "任务缺少持久化身份，请重新同步调度配置");
        var jobs = jdbc.query("SELECT j.*, c.chain_name AS target_code FROM yc_job_trigger j JOIN yc_chain c ON c.id = j.chain_id WHERE j.id = ? AND j.del_flag = 0 AND j.paused = 0",
                (r, i) -> { var job = new YcJobTrigger(); job.setId(r.getLong("id")); job.setJobKey(r.getString("job_key")); job.setChainCode(r.getString("target_code")); job.setParamsJson(r.getString("params_json")); job.setExecutionUserId(r.getObject("execution_user_id", Long.class)); job.setEnvironmentCode(r.getString("environment_code")); return job; }, request.getTriggerId());
        if (jobs.isEmpty()) throw new BizException(403, "任务不存在或已暂停");
        var job = jobs.getFirst(); requireUser(job.getExecutionUserId(), job.getChainCode()); return job;
    }
    public void requireUser(Long id, String code) {
        var targets = jdbc.queryForList("SELECT id FROM yc_chain WHERE chain_name = ? AND del_flag = '0'", Long.class, code);
        if (targets.isEmpty() || !access.allowsUser(id, ResourceAccessService.Type.FLOW, targets.getFirst(), "flow:execute")) throw new BizException(403, "任务执行用户已停用或不再具备流程执行权限，请重新授权后保存任务");
    }
    public TenantExecutionLeases.Lease holdTenant(String code) {
        Long tenant = flowTenant(code);
        var lease = leases.acquire(tenant);
        try {
            if (!tenant.equals(flowTenant(code))) throw new BizException(409, "流程归属已变化，请重试");
            return lease;
        } catch (RuntimeException failure) { lease.close(); throw failure; }
    }
    public Long flowTenant(String code) {
        var ids = jdbc.queryForList("SELECT c.tenant_id FROM yc_chain c JOIN yc_tenant t ON t.id = c.tenant_id AND t.enabled = 1 WHERE c.chain_name = ?", Long.class, code);
        if (ids.size() != 1) throw new BizException(403, "流程租户不存在或已停用");
        return ids.getFirst();
    }
    public void require(String code, YcExecuteOptions options) {
        flowTenant(code);
        String environment = options == null || options.getEnvironmentCode() == null
                ? "production" : options.getEnvironmentCode();
        if (!environment.matches("[a-z][a-z0-9_-]{0,31}")) throw new BizException(400, "逻辑环境无效");
        deployedVersion(code, environment);
        if (options == null || !("webhook".equals(options.getExecuteMode()) || "job".equals(options.getExecuteMode()))) {
            access.requireByCode(ResourceAccessService.Type.FLOW, code, "flow:execute");
            return;
        }
        if ("webhook".equals(options.getExecuteMode())) {
            if (options.getConsumerCode() == null) throw new BizException(403, "缺少使用方执行身份");
            if (options.getExecutionTenantId() == null) throw new BizException(403, "缺少使用方租户身份");
            requireTenant(code, options.getExecutionTenantId());
            requireConsumer(options.getConsumerCode(), code, environment);
            if (Boolean.TRUE.equals(options.getAsyncFlag()) && (options.getPinnedVersion() == null || options.getPinnedHash() == null)) throw new BizException(409, "排队任务缺少必需的版本快照");
        }
        if ("job".equals(options.getExecuteMode())) requireUser(options.getExecutionUserId(), code);
    }
}
