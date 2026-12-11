/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.datasource.SqlDataSourceHandler;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;
import static com.yicore.engine.dataaccess.ConnectorValues.*;

@Component
public final class MySqlDataConnector implements DataConnector {
    private final ExternalConnectionPools pools;
    private final ObjectMapper json;
    public MySqlDataConnector(ExternalConnectionPools pools, ObjectMapper json) { this.pools = pools; this.json = json; }
    @Override public ConnectorDescriptor descriptor() { return new ConnectorDescriptor(ConnectorType.MYSQL, "MySQL 查询", true, List.of("参数化只读查询", "独立连接池", "有界结果")); }
    @Override public Map<String, Object> validateConnection(Map<String, Object> submitted, Map<String, Object> existing) {
        keys(submitted, "host", "port", "database", "username", "password", "sslMode");
        var config = new LinkedHashMap<>(submitted);
        if (!text(config, "host").matches("[A-Za-z0-9.-]{1,253}|\\[[0-9A-Fa-f:]{2,45}\\]")) throw invalid("数据库主机格式无效");
        if (!text(config, "database").matches("[A-Za-z0-9_]{1,64}")) throw invalid("数据库名称格式无效");
        text(config, "username"); config.put("port", limit(config, "port", 3306, 1, 65535));
        String ssl = String.valueOf(config.getOrDefault("sslMode", "VERIFY_IDENTITY"));
        if (!Set.of("VERIFY_IDENTITY", "REQUIRED", "DISABLED").contains(ssl)) throw invalid("TLS 模式无效"); config.put("sslMode", ssl);
        if (!config.containsKey("password")) config.put("password", existing == null ? "" : existing.getOrDefault("password", ""));
        if (!(config.get("password") instanceof String)) throw invalid("密码格式无效"); return config;
    }
    @Override public Map<String, Object> publicConnection(Map<String, Object> config) { var view = new LinkedHashMap<>(config); view.remove("password"); return view; }
    @Override public boolean hasCredentials(Map<String, Object> config) { return !String.valueOf(config.getOrDefault("password", "")).isEmpty(); }
    @Override public void validateOperation(Map<String, Object> definition) {
        keys(definition, "sql", "single", "maxRows", "maxResultBytes", "maxColumnBytes");
        String sql = text(definition, "sql"); SqlDataSourceHandler.validateReadOnlyQuery(sql.replaceAll("\\$\\{[A-Za-z_][A-Za-z0-9_]*}", "?"));
        if (definition.containsKey("single") && !(definition.get("single") instanceof Boolean)) throw invalid("查询结果模式无效");
        limit(definition, "maxRows", 1000, 1, 1000); limit(definition, "maxResultBytes", 2097152, 1, 2097152); limit(definition, "maxColumnBytes", 1048576, 1, 1048576);
    }
    @Override public Object fetch(ConnectionSnapshot connection, Map<String, Object> definition, Map<String, Object> parameters, long timeoutMillis) {
        if (timeoutMillis <= 0) throw invalid("执行预算已耗尽");
        try (var lease = pools.acquire(connection)) {
            var config = new LinkedHashMap<>(definition); config.putIfAbsent("maxResultBytes", 2097152);
            boolean single = Boolean.TRUE.equals(config.remove("single"));
            if (single) config.put("maxRows", 1);
            Object result = new SqlDataSourceHandler(json, new JdbcTemplate(lease.source())).fetch(json.writeValueAsString(config), parameters, timeoutMillis);
            return single ? ((List<?>) result).isEmpty() ? null : ((List<?>) result).getFirst() : result;
        } catch (java.io.IOException failure) { throw new IllegalStateException("无法读取查询定义"); }
    }
    @Override public void test(ConnectionSnapshot connection) { fetch(connection, Map.of("sql", "SELECT 1", "single", true), Map.of(), 3000); }
}
