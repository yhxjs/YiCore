/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.TenantGuard;
import com.yicore.common.security.PermissionGuard;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;

import java.util.List;
import java.util.Set;
import java.util.Map;

/** 操作权限与资源范围取交集；所有权仅授予资源范围，不增加角色能力。 */
@Service
public class ResourceAccessService {
    public enum Type {
        FLOW("yc_chain", "chain_name"), SCRIPT("yc_script", "script_name"),
        COMPONENT("yc_component", "component_name"), CONNECTION("yc_connection", "connection_name"), OPERATION("yc_data_operation", "operation_name"), CONSUMER("yc_interaction_consumer", "consumer_name");
        private final String table;
        private final String nameColumn;
        Type(String table, String nameColumn) { this.table = table; this.nameColumn = nameColumn; }
        public String table() { return table; }
        public String nameColumn() { return nameColumn; }
        public boolean accepts(String permission) {
            return switch (this) {
                case FLOW -> permission.startsWith("flow:") && !permission.equals("flow:create")
                        || permission.startsWith("trace:")
                        || permission.startsWith("metrics:") || permission.startsWith("job:");
                case SCRIPT -> permission.startsWith("script:");
                case COMPONENT -> permission.startsWith("component:");
                case CONNECTION -> permission.startsWith("connection:");
                case OPERATION -> permission.startsWith("datasource:");
                case CONSUMER -> permission.startsWith("interaction:");
            };
        }
    }
    private final JdbcTemplate jdbc;
    private final TenantExecutionLeases leases;
    private static final class ComponentPreparation {
        final ComponentPreparation parent;
        final Long creator;
        String createdId;
        ComponentPreparation(ComponentPreparation parent, Long creator) { this.parent = parent; this.creator = creator; }
    }
    private final ThreadLocal<ComponentPreparation> preparationReads = new ThreadLocal<>();
    private final ThreadLocal<Boolean> publicationLocks = new ThreadLocal<>();
    private com.yicore.common.security.CurrentIdentityValidator identityValidator;

    @org.springframework.beans.factory.annotation.Autowired
    public void setIdentityValidator(com.yicore.common.security.CurrentIdentityValidator validator) {
        identityValidator = validator;
    }

    public <T> PreparedComponent<T> prepareUnpublishedComponent(java.util.function.Supplier<T> action) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Component creation requires a transaction");
        var previous = preparationReads.get();
        var current = new ComponentPreparation(previous, PermissionGuard.requireUser().getUserId());
        preparationReads.set(current);
        try { return new PreparedComponent<>(action.get(), current.createdId, current.creator); }
        finally {
            if (previous == null) preparationReads.remove(); else preparationReads.set(previous);
        }
    }

    public final class PreparedComponent<T> {
        private final T value;
        private final String id;
        private final Long creator;
        private PreparedComponent(T value, String id, Long creator) { this.value = value; this.id = id; this.creator = creator; }
        public T value() { return value; }
        /** The user FK would otherwise hold a shared user lock throughout compilation. */
        public void recordOwner() {
            if (preparationReads.get() != null || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException("New component ownership requires the final transaction");
            if (id == null || !creator.equals(PermissionGuard.requireUser().getUserId()))
                throw new IllegalStateException("New component creator changed");
            jdbc.update("INSERT INTO yc_resource_owner(resource_type, resource_id, user_id) VALUES ('COMPONENT', ?, ?)", id, creator);
        }
    }

    /** Take the same first lock as administration, then reload the request identity before publication writes. */
    public interface PublicationIdentity extends AutoCloseable { @Override void close(); }

    public PublicationIdentity lockPublicationAuthorization() {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                || preparationReads.get() != null) throw new IllegalStateException("Publication authorization requires its final transaction");
        jdbc.queryForObject("SELECT config_value FROM yc_sys_config WHERE config_key = 'authorization_revision' FOR UPDATE", String.class);
        var original = PermissionGuard.requireUser();
        var actor = new LoginUser();
        actor.setUserId(original.getUserId()); actor.setUserName(original.getUserName()); actor.setTokenVersion(original.getTokenVersion());
        // Password changes and logout also serialize on the user row, without the administration lock.
        try { jdbc.queryForList("SELECT id FROM yc_user WHERE id = ? FOR UPDATE NOWAIT", Long.class, actor.getUserId()); }
        catch (org.springframework.dao.DataAccessException failure) {
            if (isPublicationLockConflict(failure)) throw publicationBusy();
            throw failure;
        }
        identityValidator.validate(actor);
        if (actor.isMustChangePassword()) throw new BizException(403, "请先修改初始密码");
        com.yicore.common.security.SecurityContext.set(actor);
        Boolean previous = publicationLocks.get(); publicationLocks.set(true);
        return () -> {
            com.yicore.common.security.SecurityContext.set(original);
            if (previous == null) publicationLocks.remove(); else publicationLocks.set(previous);
        };
    }

    public ResourceAccessService(JdbcTemplate jdbc, TenantExecutionLeases leases) { this.jdbc = jdbc; this.leases = leases; }

    public record QueryScope(Long actorId, boolean unrestricted, String resourceType, String permission, Long tenantId, boolean tenantAdmin, String environmentCode) {
        public QueryScope(Long actorId, boolean unrestricted, String resourceType, String permission, Long tenantId, boolean tenantAdmin) {
            this(actorId, unrestricted, resourceType, permission, tenantId, tenantAdmin, null);
        }

        public QueryScope inEnvironment(String environmentCode) {
            return new QueryScope(actorId, unrestricted, resourceType, permission, tenantId, tenantAdmin, environmentCode);
        }
    }

    public QueryScope queryScope(Type type, String permission) {
        PermissionGuard.require(permission);
        return optionalQueryScope(type, permission);
    }

    /** 可选内部诊断：没有操作权限时用空身份形成空查询范围。 */
    public QueryScope optionalQueryScope(Type type, String permission) {
        var actor = PermissionGuard.requireUser();
        boolean allowed = type.accepts(permission) && PermissionGuard.allows(actor, permission);
        return new QueryScope(allowed ? actor.getUserId() : null,
                allowed && actor.isSuperAdmin(), type.name(), permission, actor.getTenantId(), allowed && actor.isTenantAdmin());
    }

    public void requireOperation(String permission) { PermissionGuard.require(permission); }

    public void requireOwnedRules(long id, String permission) {
        require(Type.COMPONENT, id, "component:implementation:read");
        require(Type.COMPONENT, id, permission);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_chain_draft WHERE id = ? AND owner_component_id = ?", Long.class, id, id) != 1)
            throw new BizException(404, "组件规则草稿不存在");
    }

    /** Scope before LIMIT/COUNT so granted resources remain reachable on every page. */
    public String sqlScope(Type type, String alias, String permission, List<Object> args) {
        if (!alias.matches("[A-Za-z][A-Za-z0-9_]*")) throw new IllegalArgumentException("Invalid SQL alias");
        var scope = queryScope(type, permission);
        String visibility = type == Type.FLOW ? " AND NOT EXISTS (SELECT 1 FROM yc_chain_draft private_rule WHERE private_rule.id = " + alias + ".id AND private_rule.owner_component_id IS NOT NULL)" : "";
        if (scope.unrestricted()) return visibility;
        args.add(scope.tenantId());
        if (scope.tenantAdmin()) return visibility + " AND " + alias + ".tenant_id = ?";
        args.add(type.name()); args.add(scope.actorId()); args.add(type.name()); args.add(scope.actorId()); args.add(permission);
        return visibility + " AND " + alias + ".tenant_id = ? AND (EXISTS (SELECT 1 FROM yc_resource_owner o_scope WHERE o_scope.resource_type = ? AND o_scope.resource_id = CONCAT('', " + alias + ".id) AND o_scope.user_id = ?) "
                + "OR EXISTS (SELECT 1 FROM yc_resource_grant g_scope JOIN yc_user_role ur_scope ON ur_scope.role_id = g_scope.role_id JOIN yc_role r_scope ON r_scope.id = g_scope.role_id AND r_scope.enabled = 1 "
                + "WHERE g_scope.resource_type = ? AND g_scope.resource_id = CONCAT('', " + alias + ".id) AND ur_scope.user_id = ? AND g_scope.permission_code = ?))";
    }

    /** 一次解析当前页的操作能力，供按钮和只读编辑器展示；写接口仍逐次验证。 */
    public Map<String, Set<String>> permissions(Type type, java.util.Collection<?> resourceIds) {
        var actor = PermissionGuard.requireUser();
        var ids = resourceIds.stream().map(String::valueOf).distinct().toList();
        var result = new java.util.LinkedHashMap<String, Set<String>>();
        var available = actor.isSuperAdmin()
                ? jdbc.queryForList("SELECT permission_code FROM yc_permission", String.class)
                : List.copyOf(actor.getPermissions());
        var operations = available.stream().filter(type::accepts).collect(java.util.stream.Collectors.toSet());
        ids.forEach(id -> result.put(id, new java.util.HashSet<>()));
        if (ids.isEmpty()) return result;
        if (actor.isSuperAdmin()) { result.values().forEach(p -> p.addAll(operations)); return result; }
        String table = type == Type.FLOW ? "yc_chain_draft" : type.table();
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var args = new java.util.ArrayList<Object>(ids); args.add(actor.getTenantId());
        var visible = jdbc.queryForList("SELECT CONCAT('', id) FROM " + table + " WHERE id IN (" + placeholders + ") AND tenant_id = ?", String.class, args.toArray());
        if (actor.isTenantAdmin()) { visible.forEach(id -> result.get(id).addAll(operations)); return result; }
        args = new java.util.ArrayList<Object>(); args.add(actor.getUserId()); args.add(type.name()); args.addAll(ids);
        jdbc.queryForList("SELECT resource_id FROM yc_resource_owner WHERE user_id = ? AND resource_type = ? AND resource_id IN (" + placeholders + ")", String.class, args.toArray())
                .stream().filter(visible::contains).forEach(id -> result.get(id).addAll(operations));
        args = new java.util.ArrayList<Object>(); args.add(actor.getUserId()); args.add(type.name()); args.add(actor.getTenantId()); args.addAll(ids);
        jdbc.query("SELECT g.resource_id, g.permission_code FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 WHERE ur.user_id = ? AND g.resource_type = ? AND r.tenant_id = ? AND g.resource_id IN (" + placeholders + ")",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> { String id = row.getString(1), permission = row.getString(2); if (visible.contains(id) && operations.contains(permission)) result.get(id).add(permission); }, args.toArray());
        return result;
    }

    public boolean allowsCurrent(Type type, Object id, String permission) {
        return allows(PermissionGuard.requireUser(), type, String.valueOf(id), permission);
    }

    /** 按用户 ID 重新读取有效权限，用于调度等脱离当前请求的授权检查。 */
    public boolean allowsUser(Long userId, Type type, Object id, String permission) {
        if (userId == null || id == null || !type.accepts(permission)) return false;
        var capabilities = jdbc.query("""
                SELECT r.role_code, rp.permission_code, u.tenant_id FROM yc_user u
                JOIN yc_tenant t ON t.id = u.tenant_id AND t.enabled = 1
                JOIN yc_user_role ur ON ur.user_id = u.id
                JOIN yc_role r ON r.id = ur.role_id AND r.enabled = 1 AND r.tenant_id = u.tenant_id
                LEFT JOIN yc_role_permission rp ON rp.role_id = r.id
                WHERE u.id = ? AND u.enabled = 1 AND u.del_flag = 0 AND u.must_change_password = 0
                """, (rs, row) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}, userId);
        var recipient = new LoginUser();
        recipient.setUserId(userId);
        if (capabilities.isEmpty()) return false;
        recipient.setTenantId(Long.valueOf(capabilities.getFirst()[2]));
        recipient.setTenantAdmin(capabilities.stream().anyMatch(c -> "TENANT_ADMIN".equals(c[0])));
        recipient.setSuperAdmin(capabilities.stream().anyMatch(c -> "SUPER_ADMIN".equals(c[0]) && "1".equals(c[2])));
        recipient.setPermissions(capabilities.stream().map(c -> c[1]).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet()));
        return allows(recipient, type, String.valueOf(id), permission);
    }

    public void requireDraftJson(String irJson) {
        var chain = com.yicore.runtime.ir.IrCodec.shared().decode(irJson).chain();
        requireDraft(chain.root());
        requireTenantReferences(tenantByCode(Type.FLOW, chain.code()), chain.root());
    }

    public void scope(AbstractWrapper<?, ?, ?> query, Type type, String permission) {
        var actor = PermissionGuard.requireUser();
        PermissionGuard.require(permission);
        if (type == Type.FLOW) query.apply("NOT EXISTS (SELECT 1 FROM yc_chain_draft private_rule WHERE private_rule.id = yc_chain.id AND private_rule.owner_component_id IS NOT NULL)");
        if (actor.isSuperAdmin()) return;
        query.apply(type.table() + ".tenant_id = {0}", TenantGuard.current());
        if (actor.isTenantAdmin()) return;
        query.apply("(EXISTS (SELECT 1 FROM yc_resource_owner o WHERE o.resource_type = {0} "
                        + "AND o.resource_id = CONCAT('', " + type.table() + ".id) AND o.user_id = {1}) "
                        + "OR EXISTS (SELECT 1 FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id "
                        + "JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 "
                        + "WHERE g.resource_type = {0} AND g.resource_id = CONCAT('', " + type.table() + ".id) "
                        + "AND ur.user_id = {1} AND g.permission_code = {2}))",
                type.name(), actor.getUserId(), permission);
    }

    public void requireByCode(Type type, String code, String permission) {
        String column = codeColumn(type);
        var ids = jdbc.queryForList("SELECT id FROM " + type.table() + " WHERE " + column + " = ? AND del_flag = '0'",
                String.class, code);
        if (ids.isEmpty()) throw new BizException(BizException.FORBIDDEN, "资源不存在或没有访问权限");
        require(type, ids.getFirst(), permission);
    }

    public boolean allowsByCode(Type type, String code, String permission) {
        String column = codeColumn(type);
        var ids = jdbc.queryForList("SELECT id FROM " + type.table() + " WHERE " + column + " = ?",
                String.class, code);
        return !ids.isEmpty() && allowsCurrent(type, ids.getFirst(), permission);
    }

    /** 固定表字段枚举避免把请求参数拼接到 SQL。 */
    private static String codeColumn(Type type) {
        return switch (type) { case SCRIPT -> "script_code"; case COMPONENT -> "component_code"; case OPERATION -> "operation_code"; case CONSUMER -> "consumer_code"; default -> type.nameColumn(); };
    }

    /** 固定表字段枚举避免把请求参数拼接到 SQL。 */
    public enum FlowColumn {
        STEP("yc_exec_step.chain_code"),
        JOB("yc_job_trigger.chain_code");
        private final String sql;
        FlowColumn(String sql) { this.sql = sql; }
    }

    public void scopeFlowCode(AbstractWrapper<?, ?, ?> query, FlowColumn column,
                              String permission) {
        QueryScope scope = optionalQueryScope(Type.FLOW, permission);
        if (scope.unrestricted()) return;
        if (scope.actorId() == null) { query.apply("1 = 0"); return; }
        query.apply("EXISTS (SELECT 1 FROM yc_chain tc WHERE tc.chain_name = " + column.sql + " AND tc.tenant_id = {0})", scope.tenantId());
        if (scope.tenantAdmin()) return;
        query.apply("EXISTS (SELECT 1 FROM yc_chain ac WHERE ac.chain_name = " + column.sql
                + " AND (EXISTS (SELECT 1 FROM yc_resource_owner o WHERE o.resource_type = 'FLOW' "
                + "AND o.resource_id = CONCAT('', ac.id) AND o.user_id = {0}) OR EXISTS "
                + "(SELECT 1 FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id "
                + "JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 WHERE ur.user_id = {0} "
                + "AND g.resource_type = 'FLOW' AND g.resource_id = CONCAT('', ac.id) "
                + "AND g.permission_code = {1})))", scope.actorId(), permission);
    }

    /** Private component steps additionally require implementation visibility. */
    public boolean allowsImplementationStep(String chainCode, String version) {
        if (chainCode == null || chainCode.isBlank() || version == null || version.isBlank()) return false;
        return jdbc.queryForList("SELECT DISTINCT cv.component_id FROM yc_component_version cv JOIN yc_chain c ON c.id = cv.implementation_chain_id WHERE c.chain_name = ? AND CONCAT('', cv.implementation_version_no) = ?", Long.class, chainCode, version)
                .stream().allMatch(id -> allowsCurrent(Type.COMPONENT, id, "component:implementation:read"));
    }

    public void scopeStepImplementations(AbstractWrapper<?, ?, ?> query) {
        QueryScope scope = optionalQueryScope(Type.COMPONENT, "component:implementation:read");
        if (scope.unrestricted()) return;
        String implementation = "SELECT 1 FROM yc_component_version cv JOIN yc_chain ci ON ci.id = cv.implementation_chain_id JOIN yc_component cp ON cp.id = cv.component_id "
                + "WHERE ci.chain_name = yc_exec_step.chain_code AND CONCAT('', cv.implementation_version_no) = yc_exec_step.chain_version";
        if (scope.actorId() == null) { query.apply("NOT EXISTS (" + implementation + ")"); return; }
        if (scope.tenantAdmin()) { query.apply("NOT EXISTS (" + implementation + " AND cp.tenant_id <> {0})", scope.tenantId()); return; }
        query.apply("NOT EXISTS (" + implementation + " AND NOT (cp.tenant_id = {1} AND (EXISTS (SELECT 1 FROM yc_resource_owner co WHERE co.resource_type = 'COMPONENT' "
                + "AND co.resource_id = CONCAT('', cv.component_id) AND co.user_id = {0}) OR EXISTS (SELECT 1 FROM yc_resource_grant cg "
                + "JOIN yc_user_role ur ON ur.role_id = cg.role_id JOIN yc_role cr ON cr.id = cg.role_id AND cr.enabled = 1 "
                + "WHERE cg.resource_type = 'COMPONENT' AND cg.resource_id = CONCAT('', cv.component_id) AND ur.user_id = {0} "
                + "AND cg.permission_code = 'component:implementation:read'))))", scope.actorId(), scope.tenantId());
    }

    /** 草稿在保存、校验和发布时都验证依赖，禁止伪造 IR 绕过资源选择器。 */
    public void requireDraft(NodeDefinition node) {
        if (node == null) return;
        if (node.type() == NodeType.SCRIPT && node.scriptRef() != null) {
            requireByCode(Type.SCRIPT, node.scriptRef().scriptCode(), "script:execute");
        } else if (node.type() == NodeType.COMPONENT_REF) {
            if (node.componentRef() == null) throw new BizException(BizException.FORBIDDEN, "组件引用无效");
            requireByCode(Type.COMPONENT, node.componentRef().code(), "component:use");
        } else if (node.type() == NodeType.COMPONENT) {
            requireComponent(node.component(), node.config());
        }
        node.children().forEach(this::requireDraft);
        requireDraft(node.body()); requireDraft(node.condition());
        requireDraft(node.thenBranch()); requireDraft(node.elseBranch());
        node.cases().values().forEach(this::requireDraft);
        requireDraft(node.defaultCase()); requireDraft(node.catchBody()); requireDraft(node.finallyBody());
    }

    public void requireComponent(String code, Map<String, Object> config) {
        requireOperation("component:use");
        if ("dataOperation".equals(code)) {
            requireByCode(Type.OPERATION, String.valueOf(config.get("operationCode")), "datasource:use");
        } else if (!Set.of("varAssign", "conditionJudge", "fieldMap", "flowOutput", "listProcess", "flowLoopResult", "flowLoopGuard").contains(code == null ? "" : code)) {
            // 原始 HTTP、动作和自定义扩展由开发者配置；业务人员消费发布后的组件契约。
            requireOperation("component:edit");
        }
    }

    public void require(Type type, Object id, String permission) {
        if (!allows(PermissionGuard.requireUser(), type, String.valueOf(id), permission)) {
            throw new BizException(BizException.FORBIDDEN, "没有访问此资源的权限");
        }
    }

    public void requireExecution(Long execId, String permission) {
        var tenants = jdbc.queryForList("SELECT tenant_id FROM yc_exec_log WHERE id = ? UNION SELECT tenant_id FROM yc_execution_job WHERE exec_id = ?", Long.class, execId, execId);
        if (tenants.isEmpty()) throw new BizException(403, "执行记录不存在或没有访问权限");
        tenants.forEach(TenantGuard::require);
        var codes = jdbc.queryForList("SELECT chain_name FROM yc_exec_log WHERE id = ? "
                + "UNION SELECT chain_name FROM yc_execution_job WHERE exec_id = ?", String.class, execId, execId);
        if (codes.isEmpty()) throw new BizException(BizException.FORBIDDEN, "执行记录不存在或没有访问权限");
        codes.forEach(code -> requireByCode(Type.FLOW, code, permission));
    }

    public boolean allows(LoginUser actor, Type type, String id, String permission) {
        if (!type.accepts(permission) || !PermissionGuard.allows(actor, permission)) return false;
        if (type == Type.FLOW && permission.startsWith("flow:") && jdbc.queryForObject(
                "SELECT COUNT(*) FROM yc_chain_draft WHERE id = ? AND owner_component_id IS NOT NULL", Long.class, id) > 0) return false;
        if (!TenantGuard.allows(actor, tenantId(type, id))) return false;
        if (actor.isSuperAdmin() || actor.isTenantAdmin()) return true;
        return owns(actor, type, id) || jdbc.queryForObject("""
                SELECT COUNT(*) FROM yc_resource_grant g
                JOIN yc_user_role ur ON ur.role_id = g.role_id
                JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1
                WHERE ur.user_id = ? AND g.resource_type = ? AND g.resource_id = ? AND g.permission_code = ?
                """, Long.class, actor.getUserId(), type.name(), id, permission) > 0;
    }

    public boolean owns(LoginUser actor, Type type, String id) {
        // 临时所有权仅限本次新建组件；能力和租户仍需校验。
        for (var current = preparationReads.get(); current != null; current = current.parent)
            if (type == Type.COMPONENT && id.equals(current.createdId) && actor.getUserId().equals(current.creator)) return true;
        return jdbc.queryForObject("SELECT COUNT(*) FROM yc_resource_owner "
                        + "WHERE user_id = ? AND resource_type = ? AND resource_id = ?", Long.class,
                actor.getUserId(), type.name(), id) > 0;
    }

    public Long tenantId(Type type, Object id) {
        String source = type == Type.FLOW ? "yc_chain_draft" : type.table();
        String lock = org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                && preparationReads.get() == null ? Boolean.TRUE.equals(publicationLocks.get()) ? " FOR UPDATE NOWAIT" : " FOR UPDATE" : "";
        try {
            var values = jdbc.queryForList("SELECT tenant_id FROM " + source + " WHERE id = ?" + lock, Long.class, id);
            return values.size() == 1 ? values.getFirst() : null;
        } catch (org.springframework.dao.DataAccessException failure) {
            if (Boolean.TRUE.equals(publicationLocks.get()) && isPublicationLockConflict(failure)) throw publicationBusy();
            throw failure;
        }
    }
    public static boolean isPublicationLockConflict(org.springframework.dao.DataAccessException failure) {
        return failure instanceof org.springframework.dao.PessimisticLockingFailureException
                || failure.getMostSpecificCause() instanceof java.sql.SQLException sql && sql.getErrorCode() == 3572;
    }
    private static BizException publicationBusy() { return new BizException(409, "发布资源正在修改，请稍后重新发布"); }

    public TenantExecutionLeases.Lease holdTenant(Type type, Object id) {
        Long tenant = tenantId(type, id);
        var lease = leases.acquire(tenant);
        try {
            if (!tenant.equals(tenantId(type, id))) throw new BizException(409, "资源归属已变化，请重试");
            return lease;
        } catch (RuntimeException failure) { lease.close(); throw failure; }
    }

    public Long tenantByCode(Type type, String code) {
        String source = type == Type.FLOW ? "yc_chain_draft" : type.table();
        String column = type == Type.FLOW ? "chain_code" : codeColumn(type);
        var ids = jdbc.queryForList("SELECT id FROM " + source + " WHERE " + column + " = ?", Long.class, code);
        if (ids.size() != 1) throw new BizException(403, "依赖资源不存在或租户无效");
        return tenantId(type, ids.getFirst());
    }

    public void requireTenantReferences(long tenant, NodeDefinition node) {
        if (node == null) return;
        Long dependency = null;
        if (node.type() == NodeType.SCRIPT && node.scriptRef() != null) dependency = tenantByCode(Type.SCRIPT, node.scriptRef().scriptCode());
        if (node.type() == NodeType.COMPONENT_REF && node.componentRef() != null) dependency = tenantByCode(Type.COMPONENT, node.componentRef().code());
        if (node.type() == NodeType.COMPONENT && "dataOperation".equals(node.component())) dependency = tenantByCode(Type.OPERATION, String.valueOf(node.config().get("operationCode")));
        if (dependency != null && dependency != tenant) throw new BizException(403, "不能引用其他租户的数据");
        node.children().forEach(n -> requireTenantReferences(tenant, n));
        node.cases().values().forEach(n -> requireTenantReferences(tenant, n));
        for (var n : java.util.Arrays.asList(node.body(), node.condition(), node.thenBranch(), node.elseBranch(), node.catchBody(), node.finallyBody(), node.defaultCase())) requireTenantReferences(tenant, n);
    }

    public void sameTenant(Type left, Object leftId, Type right, Object rightId) {
        Long tenant = tenantId(left, leftId);
        if (tenant == null || !tenant.equals(tenantId(right, rightId))) throw new BizException(403, "不能引用其他租户的数据");
    }

    public boolean exists(Type type, String id) {
        if (type == Type.FLOW) return jdbc.queryForObject("""
                SELECT COUNT(*) FROM (SELECT id FROM yc_chain WHERE id = ? AND del_flag = '0'
                  UNION SELECT d.id FROM yc_chain_draft d WHERE d.id = ? AND NOT EXISTS (SELECT 1 FROM yc_chain c WHERE c.id = d.id)) x
                """, Long.class, id, id) > 0;
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + type.table() + " WHERE id = ? AND del_flag = '0'",
                Long.class, id) > 0;
    }

    public void recordOwner(Type type, Object id) {
        recordOwner(type, id, TenantGuard.current());
    }
    public void recordOwner(Type type, Object id, long tenant) {
        TenantGuard.require(tenant);
        var actor = PermissionGuard.requireUser();
        String table = type == Type.FLOW ? "yc_chain_draft" : type.table();
        jdbc.update("UPDATE " + table + " SET tenant_id = ? WHERE id = ?", tenant, id);
        var preparing = preparationReads.get();
        if (preparing != null) {
            if (type != Type.COMPONENT || preparing.createdId != null || !actor.getUserId().equals(preparing.creator))
                throw new IllegalStateException("Preparation can create only one component");
            preparing.createdId = String.valueOf(id);
            return;
        }
        jdbc.update("INSERT INTO yc_resource_owner(resource_type, resource_id, user_id) VALUES (?, ?, ?)",
                type.name(), String.valueOf(id), actor.getUserId());
    }

    /** 用于管理端候选过滤；执行及数据查询仍须逐次校验所需操作。 */
    public Set<String> grantedIds(LoginUser actor, Type type, String permission) {
        if (!PermissionGuard.allows(actor, permission)) return Set.of();
        List<String> ids = jdbc.queryForList("""
                SELECT resource_id FROM yc_resource_owner WHERE user_id = ? AND resource_type = ?
                UNION
                SELECT g.resource_id FROM yc_resource_grant g
                JOIN yc_user_role ur ON ur.role_id = g.role_id
                JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1
                WHERE ur.user_id = ? AND g.resource_type = ? AND g.permission_code = ?
                """, String.class, actor.getUserId(), type.name(), actor.getUserId(), type.name(), permission);
        return ids.stream().filter(id -> TenantGuard.allows(actor, tenantId(type, id))).collect(java.util.stream.Collectors.toSet());
    }
}
