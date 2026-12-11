/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.system;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** H2 加载 V1 的身份管理表；MySQL 分区表由集成测试覆盖。 */
public final class SystemTestDatabase {
    private SystemTestDatabase() {
    }

    public static JdbcTemplate create() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:identity_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        load(jdbc, Set.of("yc_tenant", "yc_user", "yc_sys_config", "yc_role", "yc_permission",
                "yc_user_role", "yc_role_permission", "yc_menu", "yc_resource_grant", "yc_audit_log"));
        return jdbc;
    }

    static void load(JdbcTemplate jdbc, Set<String> tables) {
        var statementTable = Pattern.compile("(?is)^\\s*(?:CREATE TABLE|INSERT INTO)\\s+`?(\\w+)");
        try (var input = new ClassPathResource("db/migration/V1__current_schema.sql").getInputStream()) {
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8).replaceAll("(?m)^--.*$", "");
            var selected = new StringBuilder();
            for (String statement : sql.split(";")) {
                var match = statementTable.matcher(statement);
                if (match.find() && tables.contains(match.group(1))) selected.append(statement).append(';');
            }
            new ResourceDatabasePopulator(new ByteArrayResource(selected.toString().getBytes(StandardCharsets.UTF_8)))
                    .execute(jdbc.getDataSource());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
