/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.security.ResourceAccessService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.yicore.engine.flow.FlowModels.*;

/** Preview authorization and audit; execution uses a temporary pure snapshot. */
@Service
public final class FlowPreviewService {
    private final FlowDraftService drafts;
    private final FlowSimulation simulation;
    private final ResourceAccessService access;
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    public FlowPreviewService(FlowDraftService drafts, FlowSimulation simulation, ResourceAccessService access, ObjectMapper json, JdbcTemplate jdbc) {
        this.drafts = drafts; this.simulation = simulation; this.access = access; this.json = json; this.jdbc = jdbc;
    }
    public PreviewResult preview(long id, PreviewRequest request) {
        access.require(ResourceAccessService.Type.FLOW, id, "flow:debug");
        var draft = drafts.get(id);
        if (draft.revision() != request.revision() || !Objects.equals(draft.documentHash(), request.documentHash())) throw new BizException(409, "草稿已变化，请保存并重新打开试跑");
        var result = simulation.run(draft.document(), draft.code(), draft.name(), request, true);
        if (!result.success() && result.nodeStates().isEmpty()) return result;
        var actor = PermissionGuard.requireUser();
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, 'flow:preview', 'FLOW', ?, ?, ?)",
                actor.getUserId(), actor.getUserName(), Long.toString(id), json.valueToTree(Map.of("executionId", result.executionId(), "revision", draft.revision(), "success", result.success(), "mode", "MOCK")).toString(), access.tenantId(ResourceAccessService.Type.FLOW, id));
        return result;
    }
}
