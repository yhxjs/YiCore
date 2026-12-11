/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.security.ResourceAccessService;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ComponentLifecycleService {
    private final JdbcTemplate jdbc;
    private final ResourceAccessService access;
    private final ObjectMapper json;
    public ComponentLifecycleService(JdbcTemplate jdbc, ResourceAccessService access, ObjectMapper json) { this.jdbc = jdbc; this.access = access; this.json = json; }
    public record State(int version, String status) { }
    public record Change(@NotBlank @Pattern(regexp = "PUBLISHED|RETIRED|REVOKED") String expectedStatus,
            @NotBlank @Pattern(regexp = "PUBLISHED|RETIRED|REVOKED") String status, @NotBlank @Size(max = 500) String reason) { }
    public List<State> list(long id) {
        access.require(ResourceAccessService.Type.COMPONENT, id, "component:publish");
        return jdbc.query("SELECT version_no, status FROM yc_component_version WHERE component_id = ? ORDER BY version_no DESC", (r, i) -> new State(r.getInt(1), r.getString(2)), id);
    }
    @Transactional public void change(long id, int version, Change request) {
        access.require(ResourceAccessService.Type.COMPONENT, id, "component:publish");
        if (jdbc.update("UPDATE yc_component_version SET status = ? WHERE component_id = ? AND version_no = ? AND status = ?", request.status(), id, version, request.expectedStatus()) != 1) throw new BizException(409, "版本状态已变化，请刷新后重试");
        var actor = PermissionGuard.requireUser();
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, 'component:status', 'COMPONENT', ?, ?, ?)", actor.getUserId(), actor.getUserName(), Long.toString(id),
                json.valueToTree(Map.of("version", version, "from", request.expectedStatus(), "to", request.status(), "reason", request.reason())).toString(), access.tenantId(ResourceAccessService.Type.COMPONENT, id));
    }
}
