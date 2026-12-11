/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.security.TenantGuard;
import com.yicore.common.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;

import static com.yicore.server.system.SystemModels.AuditView;

@Service
public class AuditQueryService {
    private final JdbcTemplate jdbc;
    public AuditQueryService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public PageResult<AuditView> list(String keyword, int current, int size) {
        return list(keyword, current, size, null, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<AuditView> list(String keyword, int current, int size, Instant from, Instant until) {
        PermissionGuard.require("system:audit:read");
        Instant end = until == null ? Instant.now() : until;
        Instant start = from == null ? end.minus(Duration.ofDays(30)) : from;
        if (!start.isBefore(end) || Duration.between(start, end).compareTo(Duration.ofDays(31)) > 0) {
            throw new BizException(400, "审计查询时间范围必须大于 0 且不超过 31 天");
        }
        int page = Math.max(1, current), limit = Math.min(100, Math.max(1, size));
        String query = keyword == null ? "" : keyword.trim();
        String filter = " >= ? AND %s < ?";
        String extra = query.isEmpty() ? "" : " AND (LOCATE(?, actor_name) > 0 OR LOCATE(?, action_code) > 0)";
        boolean scoped = !PermissionGuard.requireUser().isSuperAdmin();
        if (scoped) extra += " AND tenant_id = ?";
        var parameters = new ArrayList<Object>();
        parameters.add(Timestamp.from(start)); parameters.add(Timestamp.from(end));
        if (!query.isEmpty()) { parameters.add(query); parameters.add(query); }
        if (scoped) parameters.add(TenantGuard.current());
        String columns = "id, actor_id, actor_name, action_code, resource_type, resource_id, detail_json, create_time";
        String sources = " FROM (SELECT " + columns + " FROM yc_audit_log WHERE create_time"
                + filter.formatted("create_time") + extra + " UNION ALL SELECT " + columns
                + " FROM yc_audit_log_archive WHERE terminal_at" + filter.formatted("terminal_at") + extra + ") audit";
        var args = new ArrayList<Object>(parameters);
        args.addAll(parameters);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + sources, Long.class, args.toArray());
        args.add(limit); args.add((long) (page - 1) * limit);
        var rows = jdbc.query("SELECT *" + sources + " ORDER BY create_time DESC, id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new AuditView(rs.getString("id"), rs.getString("actor_id"), rs.getString("actor_name"),
                        rs.getString("action_code"), rs.getString("resource_type"), rs.getString("resource_id"),
                        rs.getString("detail_json"), rs.getTimestamp("create_time").toInstant().toString()),
                args.toArray());
        return PageResult.of(rows, total, page, limit);
    }
}
