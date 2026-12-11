/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.dataaccess.ConnectionService;
import com.yicore.engine.dataaccess.DataConnectorRegistry;
import com.yicore.engine.dataaccess.MySqlDataConnector;
import com.yicore.engine.datasource.security.DataSourceConfigCipher;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.TenantExecutionLeases;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;

import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class BulkListQueryTest {
    private CountingJdbc jdbc;
    private LoginUser actor;

    @BeforeEach
    void setUp() {
        jdbc = new CountingJdbc(SystemTestDatabase.create().getDataSource());
        jdbc.update("INSERT INTO yc_tenant(id, tenant_code, tenant_name) VALUES (2, 'OTHER', 'Other')");
        actor = new LoginUser(); actor.setUserId(1L); actor.setTenantId(1L); actor.setSuperAdmin(true);
        actor.setPermissions(Set.of("system:user:read", "connection:read"));
        SecurityContext.set(actor);
    }

    @AfterEach
    void clear() { SecurityContext.clear(); }

    @Test
    void userListBatchesRolesWithoutChangingTenantFilterOrRoleOrder() {
        for (int id = 1; id <= 101; id++) {
            jdbc.update("INSERT INTO yc_user(id, username, display_name, tenant_id, password_hash) VALUES (?, ?, ?, ?, 'unused')",
                    id, "bulk_" + id, "Bulk " + id, id == 101 ? 2 : 1);
            jdbc.update("INSERT INTO yc_user_role(user_id, role_id) VALUES (?,3), (?,1)", id, id);
        }
        var users = new UserManagementService(jdbc, mock(AdministrationSupport.class), new com.yicore.server.auth.LoginAttemptLimiter(), new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        for (int size : List.of(1, 30, 100)) {
            jdbc.queries = 0;
            var page = users.list("bulk_", 1, size, 1L);
            assertEquals(size, page.getList().size());
            assertEquals(100, page.getTotal());
            assertTrue(page.getList().stream().allMatch(row -> row.tenantId().equals("1") && row.roleIds().equals(List.of("1", "3"))));
            assertEquals(3, jdbc.queries, "Page size must not multiply role queries");
        }
        actor.setSuperAdmin(false); actor.setTenantAdmin(true);
        assertEquals(100, users.list("bulk_", 1, 100, null).getTotal());
        assertTrue(users.list("absent", 1, 100, null).getList().isEmpty());
    }

    @Test
    void roleListBatchesPermissionsAndBoundsSearchBeforePagination() {
        for (int id = 100; id <= 600; id++) {
            jdbc.update("INSERT INTO yc_role(id, tenant_id, role_code, role_name) VALUES (?, ?, ?, ?)",
                    id, id == 600 ? 2 : 1, "BULK_" + id, "Bulk " + id);
            jdbc.update("INSERT INTO yc_role_permission VALUES (?, 'flow:read'), (?, 'flow:edit')", id, id);
        }
        var roles = new RoleManagementService(jdbc, mock(AdministrationSupport.class));
        for (int size : List.of(1, 50, 500)) {
            jdbc.queries = 0;
            var page = roles.list(1L, "BULK_", 1, size, null);
            assertEquals(Math.min(size, 100), page.getList().size());
            assertEquals(500, page.getTotal());
            assertEquals(Math.min(size, 100), page.getSize());
            assertTrue(page.getList().stream().allMatch(r -> r.tenantId().equals("1")
                    && r.permissions().equals(List.of("flow:edit", "flow:read"))));
            assertEquals(3, jdbc.queries, "Role count must not multiply permission queries");
        }
        assertEquals("200", roles.list(1L, "BULK_", 2, 100, null).getList().getFirst().id());
        assertEquals("150", roles.list(1L, "Bulk 150", 1, 20, null).getList().getFirst().id());
        actor.setSuperAdmin(false);
        assertEquals(List.of("599"), roles.list(null, "", 1, 100, "599,600").getList().stream().map(SystemModels.RoleView::id).toList());
        assertThrows(com.yicore.common.exception.BizException.class, () -> roles.list(2L, "", 1, 20, null));
        for (String ids : List.of("0", "-1", "not-an-id", "9223372036854775808", "1,".repeat(101))) {
            assertEquals(400, assertThrows(com.yicore.common.exception.BizException.class,
                    () -> roles.list(null, "", 1, 100, ids)).getCode());
        }
        jdbc.queries = 0;
        assertTrue(roles.list(null, "absent", 1, 20, null).getList().isEmpty());
        assertEquals(2, jdbc.queries);
    }

    @Test
    void roleEndpointReturnsABoundedPageAndRejectsMalformedIds() throws Exception {
        for (int id = 100; id <= 200; id++) {
            jdbc.update("INSERT INTO yc_role(id, tenant_id, role_code, role_name) VALUES (?, 1, ?, ?)",
                    id, "API_" + id, "API " + id);
        }
        var roles = new RoleManagementService(jdbc, mock(AdministrationSupport.class));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                        new SystemController(mock(UserManagementService.class), roles, mock(MenuManagementService.class)))
                .setControllerAdvice(new com.yicore.server.config.GlobalExceptionHandler()).build();
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/system/roles").param("keyword", "API_")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        var page = new ObjectMapper().readTree(response.getContentAsString()).path("data");
        assertEquals(20, page.path("list").size());
        assertEquals(101, page.path("total").asInt());
        assertEquals(1, page.path("current").asInt());
        assertEquals(400, mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/system/roles").param("ids", "1,not-an-id")).andReturn().getResponse().getStatus());
    }

    @Test
    void connectionListBatchesPermissionsAndStillFiltersBeforePagination() {
        jdbc.execute("CREATE TABLE yc_connection(id BIGINT PRIMARY KEY, tenant_id BIGINT, connection_name VARCHAR, connector_type VARCHAR, environment_name VARCHAR, config_cipher VARCHAR, revision BIGINT, enabled INT, del_flag VARCHAR DEFAULT '0', update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE yc_resource_owner(resource_type VARCHAR, resource_id VARCHAR, user_id BIGINT)");
        var cipher = new DataSourceConfigCipher(Base64.getEncoder().encodeToString(new byte[32]));
        String encrypted = cipher.encrypt("{\"host\":\"db.example\",\"password\":\"private\"}");
        for (int id = 1; id <= 31; id++) {
            jdbc.update("INSERT INTO yc_connection(id, tenant_id, connection_name, connector_type, environment_name, config_cipher, revision, enabled) VALUES (?, ?, ?, 'MYSQL', 'test', ?, 1, 1)",
                    id, id == 31 ? 2 : 1, "Connection " + id, encrypted);
            if (id <= 15 || id == 31) jdbc.update("INSERT INTO yc_resource_owner VALUES ('CONNECTION', ?, 1)", Integer.toString(id));
        }
        var access = new ResourceAccessService(jdbc, mock(TenantExecutionLeases.class));
        var connections = new ConnectionService(jdbc, new ObjectMapper(), access, cipher,
                new DataConnectorRegistry(List.of(new MySqlDataConnector(null, new ObjectMapper()))));
        jdbc.queries = 0;
        var all = connections.list("", 1);
        assertEquals(30, all.getList().size()); assertEquals(31, all.getTotal());
        assertEquals(3, jdbc.queries);
        assertTrue(all.getList().stream().noneMatch(row -> row.config().containsKey("password")));
        actor.setSuperAdmin(false);
        jdbc.queries = 0;
        var visible = connections.list("", 1);
        assertEquals(15, visible.getTotal()); assertEquals(15, visible.getList().size());
        assertTrue(visible.getList().stream().allMatch(row -> Integer.parseInt(row.id()) <= 15 && row.permissions().contains("connection:read")));
        assertEquals(5, jdbc.queries, "Permission loading must be constant for the page");
    }

    private static final class CountingJdbc extends JdbcTemplate {
        int queries;
        CountingJdbc(javax.sql.DataSource source) { super(source); }
        @Override public <T> T query(PreparedStatementCreator creator, PreparedStatementSetter setter, ResultSetExtractor<T> extractor) {
            queries++; return super.query(creator, setter, extractor);
        }
        @Override public <T> T query(String sql, ResultSetExtractor<T> extractor) {
            queries++; return super.query(sql, extractor);
        }
    }
}
