/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.server.security.JwtService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.UUID;

import static com.yicore.server.auth.AuthControllerTest.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class AuthIdentityMySqlIntegrationTest {
    private static final String ADMIN_URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33307/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";

    @Test
    void mysqlCollationAliasesShareBudgetsAndExistingUnicodeAccountsStillLogin() {
        String schema = "yc_auth_identity_it_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(ADMIN_URL + OPTIONS, USER, PASSWORD));
        admin.execute("CREATE DATABASE " + schema + " DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            String url = ADMIN_URL + schema + OPTIONS;
            Flyway.configure().dataSource(url, USER, PASSWORD).locations("classpath:db/migration")
                    .load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, USER, PASSWORD));
            jdbc.update("INSERT INTO yc_user(username,password_hash) VALUES (?,?)", "admin", "test-hash");
            Fixture fixture = fixture(jdbc);
            assertEquals(401, failure(fixture, "admin", "203.0.113.10"));
            assertEquals(429, failure(fixture, "ádmin", "203.0.113.10"));
            assertEquals(429, failure(fixture, "a\u0301dmin", "203.0.113.10"));
            assertEquals(429, failure(fixture, "ADMIN", "203.0.113.10"));
            assertEquals(2, fixture.matches().get());

            Fixture distributed = fixture(jdbc);
            List<String> aliases = List.of("admin", "ádmin", "ADMIN", "a\u0301dmin");
            for (int index = 0; index < 100; index++) {
                assertEquals(index == 99 ? 429 : 401, failure(distributed,
                        aliases.get(index % aliases.size()), "198.51.100." + index));
            }
            assertEquals(429, failure(distributed, "ádmin", "203.0.113.100"));
            assertEquals(100, distributed.matches().get());

            AuthService unlockAuth = new AuthService(jdbc, mock(JwtService.class));
            var unlock = new LoginProtectionUnlockService(unlockAuth, distributed.limiter(),
                    LoginProtectionMetrics.noop(), true);
            unlock.unlockStartup("a\u0301dmin", "INC-MYSQL-IDENTITY", true);
            assertEquals(401, failure(distributed, "ADMIN", "203.0.113.100"));
            assertEquals(101, distributed.matches().get());

            jdbc.update("DELETE FROM yc_user");
            jdbc.update("INSERT INTO yc_user(username,password_hash) VALUES (?,?)", "管理员é", "test-hash");
            Fixture unicode = fixture(jdbc);
            AuthRequest request = new AuthRequest();
            request.setUsername("管理员e\u0301");
            request.setPassword("correct");
            assertEquals("管理员é", unicode.controller().login(request, "api", servlet("203.0.113.11"),
                    new MockHttpServletResponse()).getData().get("username"));
        } finally {
            admin.execute("DROP DATABASE " + schema);
        }
    }

}
