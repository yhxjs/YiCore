/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.security;

/** 固定 SQL 片段。scope 仅由服务端创建，权限过滤先于聚合、计数及分页。 */
public final class FlowResourceSql {
    private FlowResourceSql() { }

    public static final String ACCESS = "(ac.tenant_id = #{scope.tenantId} AND (#{scope.tenantAdmin} = TRUE OR EXISTS (SELECT 1 FROM yc_resource_owner o "
            + "WHERE o.resource_type = 'FLOW' AND o.resource_id = CONCAT('', ac.id) AND o.user_id = #{scope.actorId}) "
            + "OR EXISTS (SELECT 1 FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id "
            + "JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 WHERE ur.user_id = #{scope.actorId} "
            + "AND g.resource_type = 'FLOW' AND g.resource_id = CONCAT('', ac.id) AND g.permission_code = #{scope.permission})))";

    // Omit unrestricted predicates before SQL planning so unused tenant/version columns do not force row lookups.
    public static final String LOG_SCOPE = " <if test=\"scope.environmentCode != null\"> AND l.environment_code = #{scope.environmentCode} </if> "
            + "<if test=\"!scope.unrestricted\"> AND (l.tenant_id = #{scope.tenantId} AND EXISTS "
            + "(SELECT 1 FROM yc_chain ac WHERE ac.chain_name = l.chain_name AND " + ACCESS + ")) </if> ";

    public static final String STEP_SCOPE = " <if test=\"!internalScope.unrestricted\"> AND (#{internalScope.unrestricted} = TRUE OR EXISTS "
            + "(SELECT 1 FROM yc_chain ac WHERE ac.chain_name = s.chain_code AND ac.tenant_id = #{internalScope.tenantId} "
            + "AND (#{internalScope.tenantAdmin} = TRUE OR EXISTS (SELECT 1 FROM yc_resource_owner o WHERE o.resource_type = 'FLOW' "
            + "AND o.resource_id = CONCAT('', ac.id) AND o.user_id = #{internalScope.actorId}) "
            + "OR EXISTS (SELECT 1 FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id "
            + "JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 WHERE ur.user_id = #{internalScope.actorId} "
            + "AND g.resource_type = 'FLOW' AND g.resource_id = CONCAT('', ac.id) "
            + "AND g.permission_code = #{internalScope.permission})))) "
            + "AND (#{internalScope.unrestricted} = TRUE OR NOT EXISTS (SELECT 1 FROM yc_component_version cv "
            + "JOIN yc_chain ci ON ci.id = cv.implementation_chain_id JOIN yc_component cp ON cp.id = cv.component_id WHERE ci.chain_name = s.chain_code "
            + "AND CONCAT('', cv.implementation_version_no) = s.chain_version AND NOT (cp.tenant_id = #{internalScope.tenantId} AND (#{internalScope.tenantAdmin} = TRUE OR ("
            + "EXISTS (SELECT 1 FROM yc_user_role ur JOIN yc_role r ON r.id = ur.role_id AND r.enabled = 1 "
            + "JOIN yc_role_permission rp ON rp.role_id = r.id WHERE ur.user_id = #{internalScope.actorId} "
            + "AND rp.permission_code = 'component:implementation:read') AND ("
            + "EXISTS (SELECT 1 FROM yc_resource_owner o WHERE o.resource_type = 'COMPONENT' AND o.resource_id = CONCAT('', cv.component_id) AND o.user_id = #{internalScope.actorId}) "
            + "OR EXISTS (SELECT 1 FROM yc_resource_grant g JOIN yc_user_role ur ON ur.role_id = g.role_id JOIN yc_role r ON r.id = g.role_id AND r.enabled = 1 "
            + "WHERE ur.user_id = #{internalScope.actorId} AND g.resource_type = 'COMPONENT' AND g.resource_id = CONCAT('', cv.component_id) "
            + "AND g.permission_code = 'component:implementation:read'))))))) </if> ";
}
