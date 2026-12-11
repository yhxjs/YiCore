/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.common.exception.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Publication requires a current, validated business document snapshot. */
@Service
public class FlowDocumentAuthority {
    private final JdbcTemplate jdbc;
    private final FlowRegressionService regressions;
    public FlowDocumentAuthority(JdbcTemplate jdbc, FlowRegressionService regressions) { this.jdbc = jdbc; this.regressions = regressions; }
    public void requireCurrentPublication(long id, int version, String hash) {
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM yc_chain_draft d JOIN yc_flow_version v ON v.chain_id = d.id
                WHERE d.id = ? AND v.version_no = ? AND v.compiled_hash = ?
                  AND v.draft_revision = d.revision AND v.document_hash = d.document_hash
                  AND d.validated_revision = d.revision AND d.validated_version_no = v.version_no AND d.validated_hash = v.compiled_hash
                """, Long.class, id, version, hash) != 1)
            throw new BizException(409, "画布已修改或尚未通过校验，请重新校验后发布");
    }
    public FlowRegressionService.PublicationCheck checkPublication(long id, int version, String hash) {
        requireCurrentPublication(id, version, hash);
        return regressions.checkVersion(id, version);
    }
    public void lockAndRequireUnchanged(FlowRegressionService.PublicationCheck checked, String hash) {
        regressions.requireUnchanged(checked);
        requireCurrentPublication(checked.flowId(), checked.version(), hash);
    }
    public void auditPublication(FlowRegressionService.PublicationCheck checked) {
        var actor = com.yicore.common.security.PermissionGuard.requireUser();
        jdbc.update("""
                INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id)
                SELECT ?, ?, 'flow:publish', 'FLOW', CONCAT('', id), JSON_OBJECT('revision', ?, 'version', ?), tenant_id
                FROM yc_chain_draft WHERE id = ?
                """, actor.getUserId(), actor.getUserName(), checked.revision(), checked.version(), checked.flowId());
    }
}
