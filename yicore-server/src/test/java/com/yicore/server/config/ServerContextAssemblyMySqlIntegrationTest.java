/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import com.yicore.engine.mapper.YcChainMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 使用 -Dyicore.mysql.it=true 在真实 MySQL 上验证完整应用装配与 Flyway 初始化。
 * 发布流程执行入口关闭（yicore.runtime.enabled=false）；Worker 池仍需要真实 Worker jar。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
// Stop background workers before @AfterAll removes their isolated database.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ServerContextAssemblyMySqlIntegrationTest {

    private static final String ADMIN_URL = System.getProperty(
            "yicore.mysql.url",
            "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");

    private static final String SCHEMA =
            "yicore_context_it_" + UUID.randomUUID().toString().replace("-", "");

    // Worker 池在装配时会预热 minIdle 个真实 Worker 进程，因此必须是可运行的 Worker jar；
    // CI 在 clean package 后必然存在，本地未打包时经 Assumptions 跳过。
    private static final Path WORKER_JAR = locateWorkerJar();

    private static Path locateWorkerJar() {
        // 测试工作目录是 yicore-server 模块目录，Worker jar 位于兄弟模块的 target 下
        Path candidate = Path.of("..", "yicore-script-worker", "target",
                "yicore-script-worker.jar").normalize().toAbsolutePath();
        return Files.isRegularFile(candidate) ? candidate : null;
    }

    @BeforeAll
    static void requireWorkerJar() {
        Assumptions.assumeTrue(WORKER_JAR != null,
                "yicore-script-worker.jar must be built (mvn package) before the context assembly IT");
    }

    private static final String JDBC_OPTIONS =
            "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
                    + "&createDatabaseIfNotExist=true";

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> ADMIN_URL + SCHEMA + JDBC_OPTIONS);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("yicore.security.jwt-secret",
                () -> "context-assembly-it-secret-0123456789abcdef0123456789abcdef");
        registry.add("yicore.security.bootstrap-token", () -> "context-assembly-it-bootstrap-token");
        registry.add("yicore.runtime.enabled", () -> "false");
        registry.add("yicore.runtime.worker-jar", () -> WORKER_JAR.toString());
        registry.add("yicore.execution.finalization-journal-dir",
                () -> System.getProperty("java.io.tmpdir") + "/yicore-context-it-" + SCHEMA);
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL + JDBC_OPTIONS, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + SCHEMA + "`");
        }
    }

    @Test
    void assemblesFullContextOnFlywayManagedSchema(
            @Autowired ApplicationContext context,
            @Autowired DataSource dataSource,
            @Autowired YcChainMapper chainMapper) throws SQLException {
        assertNotNull(context);
        assertNotNull(dataSource);

        // 生产路径的 Flyway 由 Spring Boot 自动配置驱动，这里校验迁移确实生效
        List<String> migrations = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT version FROM flyway_schema_history ORDER BY installed_rank")) {
            while (result.next()) {
                migrations.add(result.getString(1));
            }
        }
        assertEquals(List.of("1"), migrations);

        // 代表性装配抽查：引擎服务、安全服务与映射层各取其一
        assertTrue(context.getBeanNamesForType(
                com.yicore.engine.flow.FlowDraftService.class).length > 0,
                "FlowDraftService must be wired");
        assertTrue(context.getBeanNamesForType(
                com.yicore.server.security.JwtService.class).length > 0,
                "JwtService must be wired");
        assertNotNull(chainMapper);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void operationalQueriesEnforceResourceScopeBeforePaginationAndAggregation(
            @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc,
            @Autowired org.mybatis.spring.SqlSessionTemplate sqlSession,
            @Autowired com.yicore.engine.service.YcTraceService traces,
            @Autowired com.yicore.engine.service.YcMetricsService metrics) {
        jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (9001, 'scoped-reader', 'unused')");
        jdbc.update("INSERT INTO yc_role(id, role_code, role_name) VALUES (9001, 'SCOPED_TEST', '测试角色')");
        jdbc.update("INSERT INTO yc_user_role VALUES (9001, 9001)");
        for (String permission : List.of("trace:read", "trace:internal:read", "metrics:read")) {
            jdbc.update("INSERT INTO yc_role_permission VALUES (9001, ?)", permission);
        }
        for (long id : List.of(9101L, 9102L)) {
            jdbc.update("INSERT INTO yc_chain_draft(id, chain_code, display_name, document_json, document_hash, create_by) VALUES (?, ?, '作用域测试', '{}', ?, 9001)",
                    id, "scoped-" + id, "a".repeat(64));
            jdbc.update("INSERT INTO yc_chain_version(id, chain_id, version_no, action, ir_json, ir_schema_version, compiled_hash) "
                    + "VALUES (?, ?, 1, 'CREATE', '{}', '1.1', ?)", id, id, "a".repeat(64));
            jdbc.update("INSERT INTO yc_chain(id, chain_name, ir_json, ir_schema_version, compiled_hash, draft_version_no) "
                    + "VALUES (?, ?, '{}', '1.1', ?, 1)", id, "scoped-" + id, "a".repeat(64));
            jdbc.update("INSERT INTO yc_exec_log(id, trace_id, chain_name, trace_status, success, start_time, end_time, duration_ms, request_json, error_stack) "
                    + "VALUES (?, ?, ?, 'COMPLETE', 1, UTC_TIMESTAMP(), UTC_TIMESTAMP(), 100, 'private-request', 'private-stack')",
                    id, "scoped-trace-" + id, "scoped-" + id);
            jdbc.update("INSERT INTO yc_exec_step(id, exec_id, trace_id, step_order, chain_code, node_id, event_type, success, duration_ms) "
                    + "VALUES (?, 9101, 'scoped-trace-9101', ?, ?, ?, 'NODE_SUCCEEDED', 1, 100)",
                    id, id - 9100, "scoped-" + id, "node-" + id);
        }
        for (String permission : List.of("trace:read", "metrics:read")) {
            jdbc.update("INSERT INTO yc_resource_grant VALUES (9001, 'FLOW', '9101', ?)", permission);
        }
        var actor = new com.yicore.common.security.LoginUser();
        actor.setTenantId(1L);
        actor.setUserId(9001L);
        actor.setPermissions(java.util.Set.of("trace:read", "trace:internal:read", "metrics:read"));
        com.yicore.common.security.SecurityContext.set(actor);
        try {
            var page = traces.list(new com.yicore.engine.domain.dto.YcTraceQueryDTO());
            assertEquals(1, page.getTotal());
            var publicResult = traces.getByTraceId("scoped-trace-9101");
            org.junit.jupiter.api.Assertions.assertNull(publicResult.getRequestJson());
            org.junit.jupiter.api.Assertions.assertNull(publicResult.getErrorStack());
            assertTrue(publicResult.getSteps().isEmpty());
            assertEquals(0, publicResult.getStepTotal());
            assertEquals(403, org.junit.jupiter.api.Assertions.assertThrows(
                    com.yicore.common.exception.BizException.class,
                    () -> traces.getByTraceId("scoped-trace-9102")).getCode());
            assertEquals(1, traces.summary(new com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO()).getTotalCount());
            var query = new com.yicore.engine.domain.dto.YcMetricsQueryDTO();
            query.setStartTime(new java.util.Date(System.currentTimeMillis() - 60_000));
            query.setEndTime(new java.util.Date(System.currentTimeMillis() + 60_000));
            assertEquals(1, metrics.overview(query).getTotalCount());
            assertEquals(1, metrics.chainTop(query).size());
            assertEquals(1, metrics.trend(query).stream().mapToLong(p -> p.getTotalCount()).sum());
            assertTrue(metrics.nodeTop(query).isEmpty());

            jdbc.update("INSERT INTO yc_resource_grant VALUES (9001, 'FLOW', '9101', 'trace:internal:read')");
            sqlSession.clearCache();
            var internal = traces.getByTraceId("scoped-trace-9101");
            assertEquals(1, internal.getStepTotal());
            assertEquals(List.of("node-9101"), internal.getSteps().stream().map(s -> s.getNodeId()).toList());
            assertEquals(List.of("node-9101"), metrics.nodeTop(query).stream().map(n -> n.getNodeId()).toList());

            jdbc.update("UPDATE yc_role SET enabled = 0 WHERE id = 9001");
            sqlSession.clearCache();
            assertEquals(0, traces.list(new com.yicore.engine.domain.dto.YcTraceQueryDTO()).getTotal());
            assertEquals(0, metrics.overview(query).getTotalCount());
        } finally {
            com.yicore.common.security.SecurityContext.clear();
        }
    }

    @Test
    void administrationHttpLifecycleEnforcesPasswordAndImmediateRevocation(
            @Autowired org.springframework.web.context.WebApplicationContext context,
            @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc,
            @Autowired com.yicore.server.security.JwtService jwt,
            @Autowired com.yicore.server.security.AdminTokenValidator validator,
            @Autowired com.fasterxml.jackson.databind.ObjectMapper json) throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
                .addFilters(new com.yicore.server.security.JwtAuthFilter(jwt, validator)).build();
        // Each HTTP request must commit independently, including password writes that suspend outer transactions.
        try {
            jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (9201, 'lifecycle-admin', 'unused')");
            jdbc.update("INSERT INTO yc_user_role VALUES (9201, 1)");
            String admin = "Bearer " + jwt.createToken(9201L, "lifecycle-admin", "管理员", 1L);
            String roleResponse = mvc.perform(post("/api/system/roles").header("Authorization", admin)
                    .contentType("application/json").content("""
                        {"code":"HTTP_READER","name":"流程只读","description":"集成测试","enabled":true,"permissions":["flow:read"]}
                        """)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String roleId = json.readTree(roleResponse).path("data").asText();
            String userResponse = mvc.perform(post("/api/system/users").header("Authorization", admin)
                    .contentType("application/json").content(json.writeValueAsString(java.util.Map.of(
                            "username", "http-reader", "displayName", "只读用户", "enabled", true,
                            "password", "AdminPassword!2026", "roleIds", List.of(roleId)))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String userId = json.readTree(userResponse).path("data").asText();
            var firstLogin = mvc.perform(post("/api/auth/login").param("client", "api").contentType("application/json")
                    .content(""" 
                        {"username":"http-reader","password":"AdminPassword!2026"}
                        """)).andExpect(status().isOk()).andReturn().getResponse();
            String initialToken = "Bearer " + json.readTree(firstLogin.getContentAsString()).path("data").path("token").asText();
            mvc.perform(get("/api/auth/me").header("Authorization", initialToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.mustChangePassword").value(true))
                    .andExpect(jsonPath("$.data.menus").isEmpty());
            mvc.perform(get("/api/engine/flows").header("Authorization", initialToken)).andExpect(status().isForbidden());
            mvc.perform(post("/api/auth/password").header("Authorization", initialToken).contentType("application/json")
                    .content("""
                        {"currentPassword":"AdminPassword!2026","newPassword":"NewAdminPassword!2026"}
                        """)).andExpect(status().isOk());
            mvc.perform(get("/api/auth/me").header("Authorization", initialToken)).andExpect(status().isUnauthorized());
            String freshResponse = mvc.perform(post("/api/auth/login").param("client", "api").contentType("application/json")
                    .content("""
                        {"username":"http-reader","password":"NewAdminPassword!2026"}
                        """)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String freshToken = "Bearer " + json.readTree(freshResponse).path("data").path("token").asText();
            mvc.perform(get("/api/auth/me").header("Authorization", freshToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.mustChangePassword").value(false))
                    .andExpect(jsonPath("$.data.menus").isNotEmpty());
            mvc.perform(get("/api/engine/flows").header("Authorization", freshToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
            mvc.perform(get("/api/system/users").header("Authorization", freshToken)).andExpect(status().isForbidden());
            mvc.perform(put("/api/system/roles/" + roleId).header("Authorization", admin).contentType("application/json")
                    .content("""
                        {"code":"HTTP_READER","name":"流程只读","description":"已撤权","enabled":true,"permissions":[],"revision":1}
                        """)).andExpect(status().isOk());
            mvc.perform(get("/api/engine/flows").header("Authorization", freshToken)).andExpect(status().isForbidden());
            mvc.perform(put("/api/system/users/" + userId).header("Authorization", admin).contentType("application/json")
                    .content(json.writeValueAsString(java.util.Map.of("username", "http-reader", "displayName", "只读用户",
                            "enabled", false, "roleIds", List.of(roleId), "revision", 2))))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/auth/me").header("Authorization", freshToken)).andExpect(status().isUnauthorized());
            assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM yc_audit_log WHERE actor_id = 9201", Long.class) >= 4);
        } finally {
            com.yicore.common.security.SecurityContext.clear();
            // Remove only this scenario's committed fixtures; the class drops its dedicated schema after all tests.
            jdbc.update("DELETE FROM yc_audit_log WHERE actor_id IN (SELECT id FROM yc_user WHERE username IN ('lifecycle-admin', 'http-reader'))");
            jdbc.update("DELETE FROM yc_user WHERE username IN ('lifecycle-admin', 'http-reader')");
            jdbc.update("DELETE FROM yc_role WHERE tenant_id = 1 AND role_code = 'HTTP_READER'");
        }
    }
}
