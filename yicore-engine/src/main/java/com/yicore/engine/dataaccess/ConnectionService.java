/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.engine.datasource.security.DataSourceConfigCipher;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;

@Service
public class ConnectionService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ResourceAccessService access;
    private final DataSourceConfigCipher cipher;
    private final DataConnectorRegistry connectors;
    public ConnectionService(JdbcTemplate jdbc, ObjectMapper json, ResourceAccessService access, DataSourceConfigCipher cipher, DataConnectorRegistry connectors) {
        this.jdbc = jdbc; this.json = json; this.access = access; this.cipher = cipher; this.connectors = connectors;
    }
    public com.yicore.common.web.PageResult<ConnectionView> list(String keyword, int current) {
        var args = new ArrayList<Object>(); args.add(keyword == null ? "" : keyword.trim());
        String where = " FROM yc_connection c WHERE c.del_flag = '0' AND LOCATE(?, c.connection_name) > 0" + access.sqlScope(Type.CONNECTION, "c", "connection:read", args);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        int page = Math.max(1, current); args.add(30); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT c.*" + where + " ORDER BY c.update_time DESC, c.id DESC LIMIT ? OFFSET ?", this::view, args.toArray());
        var permissions = access.permissions(Type.CONNECTION, rows.stream().map(ConnectionView::id).toList());
        return com.yicore.common.web.PageResult.of(rows.stream().map(row -> withPermissions(row, permissions.get(row.id()))).toList(), total, page, 30);
    }
    public ConnectionView get(long id) {
        access.require(Type.CONNECTION, id, "connection:read");
        var rows = jdbc.query("SELECT * FROM yc_connection WHERE id = ? AND del_flag = '0'", this::view, id);
        if (rows.isEmpty()) throw new BizException(404, "数据连接不存在"); var row = rows.getFirst();
        return withPermissions(row, access.permissions(Type.CONNECTION, List.of(id)).get(row.id()));
    }
    private ConnectionView view(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        var type = ConnectorType.valueOf(row.getString("connector_type"));
        var config = decode(cipher.decrypt(row.getString("config_cipher"))); var connector = connectors.require(type);
        return new ConnectionView(row.getString("id"), row.getString("connection_name"), type, row.getString("environment_name"),
                connector.publicConnection(config), connector.hasCredentials(config), row.getLong("revision"), row.getBoolean("enabled"), Set.of());
    }
    private static ConnectionView withPermissions(ConnectionView row, Set<String> permissions) {
        return new ConnectionView(row.id(), row.name(), row.type(), row.environment(), row.config(), row.hasCredentials(), row.revision(), row.enabled(), permissions);
    }
    @Transactional public String save(Long id, ConnectionRequest request) {
        access.requireOperation("connection:manage");
        if (id != null) access.require(Type.CONNECTION, id, "connection:manage");
        Map<String, Object> existing = null;
        if (id != null) {
            var rows = jdbc.query("SELECT revision, connector_type, config_cipher FROM yc_connection WHERE id = ? AND del_flag = '0' FOR UPDATE",
                    (r, i) -> new Stored(r.getLong(1), ConnectorType.valueOf(r.getString(2)), r.getString(3)), id);
            if (rows.isEmpty()) throw new BizException(404, "数据连接不存在"); var row = rows.getFirst();
            if (!Objects.equals(row.revision(), request.revision())) throw new BizException(409, "连接已修改，请刷新后重试");
            if (row.type() != request.type()) throw new BizException(400, "连接类型不可修改，请新建连接");
            existing = decode(cipher.decrypt(row.cipher()));
        }
        if (request.name() == null || request.name().isBlank() || request.name().length() > 128 || request.environment() == null || !request.environment().matches("[A-Za-z0-9_-]{1,64}")) throw new BizException(400, "连接名称或环境标识无效");
        var config = connectors.require(request.type()).validateConnection(request.config(), existing);
        String serialized = write(config); if (serialized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65536) throw new BizException(400, "连接配置超过大小限制");
        String encrypted = cipher.encrypt(serialized);
        if (id == null) {
            id = IdUtil.getSnowflakeNextId();
            jdbc.update("INSERT INTO yc_connection(id, connection_name, connector_type, environment_name, config_cipher, enabled, create_by) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    id, request.name().trim(), request.type().name(), request.environment(), encrypted, request.enabled(), PermissionGuard.requireUser().getUserId());
            access.recordOwner(Type.CONNECTION, id);
        } else jdbc.update("UPDATE yc_connection SET connection_name = ?, environment_name = ?, config_cipher = ?, enabled = ?, revision = revision + 1, update_time = NOW() WHERE id = ?",
                request.name().trim(), request.environment(), encrypted, request.enabled(), id);
        audit("connection:save", id, Map.of("type", request.type().name(), "environment", request.environment(), "enabled", request.enabled())); return Long.toString(id);
    }
    /** Internal execution path; a published operation delegates the connection capability. */
    ConnectionSnapshot snapshot(long id) {
        var rows = jdbc.query("SELECT revision, connector_type, config_cipher FROM yc_connection WHERE id = ? AND enabled = 1 AND del_flag = '0'",
                (r, i) -> new ConnectionSnapshot(id, r.getLong(1), ConnectorType.valueOf(r.getString(2)), decode(cipher.decrypt(r.getString(3)))), id);
        if (rows.isEmpty()) throw new BizException(409, "数据连接不可用"); return rows.getFirst();
    }

    ConnectionSnapshot snapshot(long sourceId, String environmentCode) {
        String environment = environmentCode == null || environmentCode.isBlank() ? "production" : environmentCode;
        var rows = jdbc.query("""
                SELECT target.id, target.revision, target.connector_type, target.config_cipher
                FROM yc_environment_connection m
                JOIN yc_connection source ON source.id = m.source_connection_id AND source.tenant_id = m.tenant_id
                    AND source.enabled = 1 AND source.del_flag = '0'
                JOIN yc_connection target ON target.id = m.target_connection_id AND target.tenant_id = m.tenant_id
                    AND target.connector_type = source.connector_type AND target.enabled = 1 AND target.del_flag = '0'
                WHERE m.environment_code = ? AND m.source_connection_id = ?
                """, (r, i) -> new ConnectionSnapshot(r.getLong(1), r.getLong(2), ConnectorType.valueOf(r.getString(3)),
                decode(cipher.decrypt(r.getString(4)))), environment, sourceId);
        if (rows.isEmpty()) throw new BizException(409, "当前环境缺少可用的数据连接绑定");
        if (rows.size() != 1) throw new BizException(409, "当前环境的数据连接绑定无效");
        return rows.getFirst();
    }

    public List<EnvironmentConnectionMapping> environmentMappings(long sourceId) {
        access.require(Type.CONNECTION, sourceId, "connection:manage");
        return jdbc.query("SELECT environment_code, source_connection_id, target_connection_id FROM yc_environment_connection WHERE source_connection_id = ? ORDER BY environment_code",
                (r, i) -> new EnvironmentConnectionMapping(r.getString(1), r.getString(2), r.getString(3)), sourceId);
    }

    public List<EnvironmentConnectionTarget> environmentTargets(long sourceId) {
        access.require(Type.CONNECTION, sourceId, "connection:manage");
        var source = jdbc.query("SELECT connector_type, tenant_id FROM yc_connection WHERE id = ? AND del_flag = '0'",
                (r, i) -> new ConnectionType(r.getString(1), r.getLong(2)), sourceId);
        if (source.isEmpty()) throw new BizException(404, "源连接不存在");
        var args = new ArrayList<Object>();
        args.add(source.getFirst().tenantId());
        args.add(source.getFirst().type());
        String scope = access.sqlScope(Type.CONNECTION, "c", "connection:manage", args);
        return jdbc.query("SELECT c.id, c.connection_name, c.connector_type, c.enabled FROM yc_connection c WHERE c.tenant_id = ? AND c.connector_type = ? AND c.del_flag = '0'" + scope + " ORDER BY c.connection_name, c.id LIMIT 200",
                (r, i) -> new EnvironmentConnectionTarget(r.getString(1), r.getString(2), ConnectorType.valueOf(r.getString(3)), r.getBoolean(4)), args.toArray());
    }

    @Transactional
    public void saveEnvironmentMapping(long sourceId, EnvironmentConnectionMapping mapping) {
        access.require(Type.CONNECTION, sourceId, "connection:manage");
        if (mapping == null || !Set.of("development", "test", "production").contains(mapping.environmentCode())
                || mapping.targetConnectionId() == null || !mapping.targetConnectionId().matches("[1-9][0-9]{0,18}"))
            throw new BizException(400, "目标逻辑环境或连接无效");
        long targetId;
        try { targetId = Long.parseLong(mapping.targetConnectionId()); }
        catch (NumberFormatException invalid) { throw new BizException(400, "目标连接 ID 无效"); }
        access.require(Type.CONNECTION, targetId, "connection:manage");
        access.sameTenant(Type.CONNECTION, sourceId, Type.CONNECTION, targetId);
        var source = jdbc.query("SELECT connector_type, tenant_id FROM yc_connection WHERE id = ? AND enabled = 1 AND del_flag = '0'",
                (r, i) -> new ConnectionType(r.getString(1), r.getLong(2)), sourceId);
        var target = jdbc.query("SELECT connector_type, tenant_id FROM yc_connection WHERE id = ? AND enabled = 1 AND del_flag = '0'",
                (r, i) -> new ConnectionType(r.getString(1), r.getLong(2)), targetId);
        if (source.size() != 1 || target.size() != 1 || !source.getFirst().type().equals(target.getFirst().type())
                || source.getFirst().tenantId() != target.getFirst().tenantId())
            throw new BizException(409, "目标连接必须启用且与源连接类型、租户一致");
        String actor = PermissionGuard.requireUser().getUserName();
        jdbc.update("""
                INSERT INTO yc_environment_connection(environment_code, source_connection_id, target_connection_id, tenant_id, update_by)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE target_connection_id = VALUES(target_connection_id), tenant_id = VALUES(tenant_id), update_by = VALUES(update_by)
                """, mapping.environmentCode(), sourceId, targetId, source.getFirst().tenantId(), actor);
        audit("connection:environment-map", sourceId, Map.of("environment", mapping.environmentCode(), "targetConnectionId", targetId));
    }

    @Transactional
    public void deleteEnvironmentMapping(long sourceId, String environmentCode) {
        access.require(Type.CONNECTION, sourceId, "connection:manage");
        if (!Set.of("development", "test", "production").contains(environmentCode)) throw new BizException(400, "逻辑环境连接绑定无效");
        jdbc.update("DELETE FROM yc_environment_connection WHERE environment_code = ? AND source_connection_id = ?", environmentCode, sourceId);
        audit("connection:environment-unmap", sourceId, Map.of("environment", environmentCode));
    }
    public boolean test(long id) {
        try (var tenantLease = access.holdTenant(Type.CONNECTION, id)) {
            access.require(Type.CONNECTION, id, "connection:test");
            boolean success;
            Long revision = null;
            try { var snapshot = snapshot(id); revision = snapshot.revision(); connectors.require(snapshot.type()).test(snapshot); success = true; }
            catch (RuntimeException failure) {
                DataAccessDiagnostics.warn("connection:test", id, id, revision, com.yicore.common.web.TraceIdUtil.getOrCreate(), failure);
                success = false;
            }
            audit("connection:test", id, Map.of("success", success)); return success;
        }
    }
    private void audit(String action, long id, Map<String, Object> detail) {
        var user = PermissionGuard.requireUser(); jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, 'CONNECTION', ?, ?, ?)",
                user.getUserId(), user.getUserName(), action, Long.toString(id), write(detail), access.tenantId(Type.CONNECTION, id));
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (java.io.IOException e) { throw new IllegalStateException(e); } }
    private Map<String, Object> decode(String value) { try { return json.readValue(value, new TypeReference<Map<String, Object>>() { }); } catch (java.io.IOException e) { throw new IllegalStateException("连接配置无法读取"); } }
    private record Stored(long revision, ConnectorType type, String cipher) { }
    private record ConnectionType(String type, long tenantId) { }
}
