/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.PermissionGuard;
import com.yicore.common.web.PageResult;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.trace.TraceDetailSanitizer;
import com.yicore.runtime.contract.FieldSchema;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;
import static com.yicore.engine.dataaccess.ConnectorValues.*;

@Service
public class DataOperationService {
    private final JdbcTemplate jdbc;
    private final DataOperationRepository repository;
    private final ResourceAccessService access;
    private final ConnectionService connections;
    private final DataConnectorRegistry connectors;
    private final ObjectMapper json;
    public DataOperationService(JdbcTemplate jdbc, DataOperationRepository repository, ResourceAccessService access,
            ConnectionService connections, DataConnectorRegistry connectors, ObjectMapper json) {
        this.jdbc = jdbc; this.repository = repository; this.access = access; this.connections = connections; this.connectors = connectors; this.json = json;
    }
    public PageResult<OperationContract> catalog(String keyword, int current) {
        var args = new ArrayList<Object>(); args.add(trim(keyword)); args.add(trim(keyword));
        String where = " FROM yc_data_operation o JOIN yc_data_operation_version v ON v.operation_id = o.id AND v.version_no = o.published_version_no "
                + "WHERE o.del_flag = '0' AND o.enabled = 1 AND (LOCATE(?, v.operation_name) > 0 OR LOCATE(?, o.operation_code) > 0)" + access.sqlScope(Type.OPERATION, "o", "datasource:read", args);
        int page = Math.max(1, current);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        args.add(30); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT o.id, o.operation_code, v.*" + where + " ORDER BY o.id DESC LIMIT ? OFFSET ?", (r, i) -> publicView(r), args.toArray());
        var permissions = access.permissions(Type.OPERATION, rows.stream().map(OperationContract::id).toList());
        return PageResult.of(rows.stream().map(r -> withPermissions(r, permissions.get(r.id()))).toList(), total, page, 30);
    }
    public OperationContract contract(String code, int version) {
        access.requireByCode(Type.OPERATION, code, "datasource:read");
        var artifact = repository.require(code, version);
        return artifact.contract(access.permissions(Type.OPERATION, List.of(artifact.id())).get(Long.toString(artifact.id())));
    }
    public List<OperationContract> versions(long id) {
        access.require(Type.OPERATION, id, "datasource:read");
        var permissions = access.permissions(Type.OPERATION, List.of(id)).get(Long.toString(id));
        return jdbc.query("""
                SELECT o.id, o.operation_code, v.* FROM yc_data_operation o JOIN yc_data_operation_version v ON v.operation_id = o.id
                WHERE o.id = ? AND o.del_flag = '0' AND o.enabled = 1 ORDER BY v.version_no DESC
                """, (r, i) -> withPermissions(publicView(r), permissions), id);
    }
    public PageResult<OperationDraft> drafts(String keyword, int current) {
        var args = new ArrayList<Object>(); args.add(trim(keyword));
        String where = " FROM yc_data_operation o WHERE o.del_flag = '0' AND LOCATE(?, o.operation_name) > 0" + access.sqlScope(Type.OPERATION, "o", "datasource:manage", args);
        int page = Math.max(1, current);
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray()); args.add(30); args.add((long) (page - 1) * 30);
        var rows = jdbc.query("SELECT o.*" + where + " ORDER BY o.id DESC LIMIT ? OFFSET ?", (r, i) -> draftView(r), args.toArray());
        var permissions = access.permissions(Type.OPERATION, rows.stream().map(OperationDraft::id).toList());
        return PageResult.of(rows.stream().map(r -> new OperationDraft(r.id(), r.draft(), r.revision(), r.publishedVersion(), permissions.get(r.id()))).toList(), total, page, 30);
    }
    public OperationDraft draft(long id) {
        access.require(Type.OPERATION, id, "datasource:manage"); var r = stored(id, false);
        return new OperationDraft(r.id(), r.draft(), r.revision(), r.publishedVersion(), access.permissions(Type.OPERATION, List.of(id)).get(r.id()));
    }
    @Transactional public String save(Long id, OperationRequest request) {
        access.requireOperation("datasource:manage");
        if (id != null) access.require(Type.OPERATION, id, "datasource:manage");
        validate(request); Long connection = connectionId(request);
        if (connection != null) {
            long tenant = id == null ? com.yicore.common.security.TenantGuard.current() : access.tenantId(Type.OPERATION, id);
            if (!java.util.Objects.equals(tenant, access.tenantId(Type.CONNECTION, connection))) throw invalid("数据操作与连接必须属于同一租户");
            lockConnection(connection, request.type());
        }
        if (id == null) {
            id = IdUtil.getSnowflakeNextId();
            try {
                jdbc.update("""
                        INSERT INTO yc_data_operation(id, operation_code, operation_name, description, connector_type, connection_id,
                            definition_json, input_schema_json, output_schema_json, create_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, id, request.code(), request.name().trim(), trim(request.description()), request.type().name(), connection,
                        repository.write(request.definition()), repository.write(request.inputSchema()), repository.write(request.outputSchema()), PermissionGuard.requireUser().getUserId());
            } catch (DuplicateKeyException failure) { throw invalid("数据操作编码已存在"); }
            access.recordOwner(Type.OPERATION, id);
        } else {
            var current = stored(id, true); revision(current, request.revision());
            if (!current.draft().code().equals(request.code()) || current.draft().type() != request.type()) throw invalid("操作编码和类型不可修改，请创建新操作");
            jdbc.update("""
                    UPDATE yc_data_operation SET operation_name = ?, description = ?, connection_id = ?, definition_json = ?, input_schema_json = ?,
                        output_schema_json = ?, revision = revision + 1, update_time = NOW() WHERE id = ?
                    """, request.name().trim(), trim(request.description()), connection, repository.write(request.definition()), repository.write(request.inputSchema()), repository.write(request.outputSchema()), id);
        }
        audit("datasource:save", id, Map.of("type", request.type().name())); return Long.toString(id);
    }
    @Transactional public OperationContract publish(long id, long expectedRevision) {
        access.require(Type.OPERATION, id, "datasource:publish");
        var draft = stored(id, false); revision(draft, expectedRevision); validate(draft.draft());
        Long connection = connectionId(draft.draft()); if (connection != null) { access.sameTenant(Type.OPERATION, id, Type.CONNECTION, connection); lockConnection(connection, draft.draft().type()); }
        draft = stored(id, true); revision(draft, expectedRevision); var request = draft.draft();
        int version = jdbc.queryForObject("SELECT COALESCE(MAX(version_no), 0) + 1 FROM yc_data_operation_version WHERE operation_id = ?", Integer.class, id);
        String hash = repository.hash(request.type(), connection, request.definition(), request.inputSchema(), request.outputSchema());
        jdbc.update("""
                INSERT INTO yc_data_operation_version(operation_id, version_no, operation_name, description, connector_type, connection_id,
                    definition_json, input_schema_json, output_schema_json, definition_hash, published_by)
                SELECT id, ?, operation_name, description, connector_type, connection_id, definition_json, input_schema_json, output_schema_json, ?, ?
                FROM yc_data_operation WHERE id = ?
                """, version, hash, PermissionGuard.requireUser().getUserId(), id);
        jdbc.update("UPDATE yc_data_operation SET published_version_no = ?, revision = revision + 1, update_time = NOW() WHERE id = ?", version, id);
        audit("datasource:publish", id, Map.of("version", version, "definitionHash", hash));
        return repository.require(request.code(), version).contract(access.permissions(Type.OPERATION, List.of(id)).get(Long.toString(id)));
    }
    @Transactional
    public PreviewResult preview(long id, PreviewRequest request) {
        access.require(Type.OPERATION, id, "datasource:manage"); var draft = stored(id, false).draft();
        Long connection = connectionId(draft);
        if (connection != null) access.sameTenant(Type.OPERATION, id, Type.CONNECTION, connection);
        if (request.live()) {
            access.require(Type.OPERATION, id, "datasource:test");
            if (connection != null) access.require(Type.CONNECTION, connection, "connection:test");
        }
        long started = System.nanoTime(); Long actualRevision = null;
        try {
            var input = object(new FieldSchema(draft.inputSchema()).normalizeInput(request.input()));
            ConnectionSnapshot snapshot = request.live() && connection != null ? connections.snapshot(connection) : null;
            actualRevision = snapshot == null ? null : snapshot.revision();
            Object data = request.live() ? connectors.require(draft.type()).fetch(snapshot, draft.definition(), input, 3000)
                    : request.sample() != null ? request.sample() : draft.type() == ConnectorType.STATIC ? draft.definition().get("data") : null;
            var envelope = new LinkedHashMap<String, Object>(); envelope.put("data", data);
            SampleSchema.checkBudget(envelope, 0);
            if (repository.write(envelope).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65_536) throw invalid("预览超过 64 KiB，请收紧查询范围");
            Object safe = json.readValue(new TraceDetailSanitizer(json, 20, 65_536).sanitize(SampleSchema.mask(envelope, draft.outputSchema())), Object.class);
            var schema = SampleSchema.infer(safe);
            boolean conforms;
            try { new FieldSchema(draft.outputSchema()).projectOutput(envelope); conforms = true; }
            catch (IllegalArgumentException failure) { conforms = false; }
            audit("datasource:preview", id, Map.of("live", request.live(), "success", true));
            return new PreviewResult(true, safe, schema, elapsed(started), actualRevision,
                    conforms ? "预览完成；推断字段仅作为样例提示，请确认必填和类型" : "数据已获取，但与输出契约不一致，请修改字段契约后发布");
        } catch (RuntimeException | java.io.IOException failure) {
            DataAccessDiagnostics.warn("datasource:preview", id, connection, actualRevision,
                    com.yicore.common.web.TraceIdUtil.getOrCreate(), failure);
            audit("datasource:preview", id, Map.of("live", request.live(), "success", false));
            return new PreviewResult(false, null, Map.of(), elapsed(started), actualRevision, "预览失败，请检查输入、连接、结果大小和字段契约；外部错误内容不对外返回");
        }
    }
    @Transactional public void delete(long id, long expectedRevision) {
        access.require(Type.OPERATION, id, "datasource:manage"); var current = stored(id, true); revision(current, expectedRevision);
        var references = jdbc.queryForList("SELECT id FROM yc_ref_index WHERE ref_type = 'DATA_OPERATION' AND LEFT(ref_key, CHAR_LENGTH(?) + 1) = CONCAT(?, '@') LIMIT 1 FOR UPDATE", Long.class, current.draft().code(), current.draft().code());
        if (!references.isEmpty()) throw new BizException(409, "数据操作已被流程引用，请保留该资源");
        jdbc.update("UPDATE yc_data_operation SET del_flag = '1', revision = revision + 1 WHERE id = ?", id);
        audit("datasource:delete", id, Map.of());
    }
    private void validate(OperationRequest request) {
        if (request.code() == null || !request.code().matches("[A-Za-z][A-Za-z0-9_-]{0,127}") || request.name() == null || request.name().isBlank() || request.name().length() > 128) throw invalid("数据操作编码或名称无效");
        for (var definition : List.of(request.inputSchema(), request.outputSchema())) {
            var schema = new FieldSchema(definition);
            if (!schema.isObject() || schema.propertyNames().stream().anyMatch(n -> !n.matches("[A-Za-z_][A-Za-z0-9_]*"))) throw invalid("输入输出必须为对象，顶层字段使用字母、数字和下划线");
        }
        if (!new FieldSchema(request.outputSchema()).propertyNames().equals(Set.of("data"))) throw invalid("输出契约需要 data 字段，用于存放查询结果");
        if (repository.write(request).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 262144) throw invalid("数据操作定义超过 256 KiB");
        connectors.require(request.type()).validateOperation(request.definition());
        var fields = new FieldSchema(request.inputSchema()).propertyNames();
        if (request.type() == ConnectorType.HTTP && request.definition().containsKey("idempotency")) {
            String field = text(object(request.definition().get("idempotency")), "inputField");
            var properties = object(request.inputSchema().get("properties"));
            if (!fields.contains(field) || !"string".equals(object(properties.get(field)).get("type"))
                    || !(request.inputSchema().get("required") instanceof List<?> required) || !required.contains(field)) throw invalid("幂等键必须声明为必填文本输入字段；同一业务请求重试时保持相同值");
        }
        String template = String.valueOf(request.definition().getOrDefault(request.type() == ConnectorType.MYSQL ? "sql" : "path", ""));
        var params = java.util.regex.Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}").matcher(template);
        while (params.find()) if (!fields.contains(params.group(1))) throw invalid("操作参数未在输入契约中声明");
        if (request.type() == ConnectorType.HTTP) for (Object field : object(request.definition().getOrDefault("query", Map.of())).values()) if (!fields.contains(field)) throw invalid("查询参数未在输入契约中声明");
        Long connection = connectionId(request);
        if (request.type() == ConnectorType.STATIC ? connection != null : connection == null) throw invalid("请按数据类型选择连接");
    }
    private void lockConnection(long id, ConnectorType type) {
        access.require(Type.CONNECTION, id, "connection:use");
        var rows = jdbc.queryForList("SELECT connector_type FROM yc_connection WHERE id = ? AND enabled = 1 AND del_flag = '0' FOR SHARE NOWAIT", String.class, id);
        if (rows.isEmpty() || !type.name().equals(rows.getFirst())) throw invalid("连接不可用或类型不匹配");
    }
    private OperationDraft stored(long id, boolean lock) {
        var rows = jdbc.query("SELECT * FROM yc_data_operation WHERE id = ? AND del_flag = '0'" + (lock ? " FOR UPDATE" : ""), (r, i) -> draftView(r), id);
        if (rows.isEmpty()) throw new BizException(404, "数据操作不存在"); return rows.getFirst();
    }
    private OperationDraft draftView(ResultSet r) throws SQLException {
        var request = new OperationRequest(r.getString("operation_code"), r.getString("operation_name"), r.getString("description"), ConnectorType.valueOf(r.getString("connector_type")),
                r.getString("connection_id"), repository.read(r.getString("definition_json")), repository.read(r.getString("input_schema_json")), repository.read(r.getString("output_schema_json")), r.getLong("revision"));
        return new OperationDraft(r.getString("id"), request, r.getLong("revision"), r.getObject("published_version_no", Integer.class), Set.of());
    }
    private OperationContract publicView(ResultSet r) throws SQLException {
        return new OperationContract(r.getString("id"), r.getString("operation_code"), r.getString("operation_name"), r.getString("description"), ConnectorType.valueOf(r.getString("connector_type")),
                r.getInt("version_no"), r.getString("definition_hash"), repository.read(r.getString("input_schema_json")), repository.read(r.getString("output_schema_json")), Set.of());
    }
    private static OperationContract withPermissions(OperationContract r, Set<String> permissions) { return new OperationContract(r.id(), r.code(), r.name(), r.description(), r.type(), r.version(), r.definitionHash(), r.inputSchema(), r.outputSchema(), permissions); }
    private static Long connectionId(OperationRequest r) { 
        if (r.connectionId() == null || r.connectionId().isBlank()) return null;
        if (!r.connectionId().matches("[1-9][0-9]{0,18}")) throw invalid("连接 ID 无效");
        try { return Long.parseLong(r.connectionId()); }
        catch (NumberFormatException failure) { throw invalid("连接 ID 无效"); }
     }
    private static String trim(String value) { return value == null ? "" : value.trim(); }
    private static void revision(OperationDraft draft, Long expected) { if (!Objects.equals(draft.revision(), expected)) throw new BizException(409, "数据操作已被修改，请刷新后重试"); }
    private static long elapsed(long started) { return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }
    private void audit(String action, long id, Map<String, Object> details) {
        var actor = PermissionGuard.requireUser();
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, 'OPERATION', ?, ?, ?)",
                actor.getUserId(), actor.getUserName(), action, Long.toString(id), repository.write(details), access.tenantId(Type.OPERATION, id));
    }
}
