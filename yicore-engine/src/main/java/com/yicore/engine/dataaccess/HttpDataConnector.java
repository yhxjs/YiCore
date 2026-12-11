/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.datasource.HttpDataSourceHandler;
import com.yicore.engine.runtime.http.transport.OutboundHttpPath;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import static com.yicore.engine.dataaccess.DataAccessModels.*;
import static com.yicore.engine.dataaccess.ConnectorValues.*;

@Component
public final class HttpDataConnector implements DataConnector {
    private static final Pattern PARAMETER = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private final HttpDataSourceHandler handler;
    private final ObjectMapper json;
    private final java.util.concurrent.Semaphore concurrency = new java.util.concurrent.Semaphore(16);
    public HttpDataConnector(HttpDataSourceHandler handler, ObjectMapper json) { this.handler = handler; this.json = json; }
    @Override public ConnectorDescriptor descriptor() { return new ConnectorDescriptor(ConnectorType.HTTP, "HTTP API", true, List.of("路径与查询参数", "JSON 请求与响应", "出站访问控制")); }
    @Override public Map<String, Object> validateConnection(Map<String, Object> submitted, Map<String, Object> existing) {
        keys(submitted, "baseUrl", "headers");
        var config = new LinkedHashMap<>(submitted);
        try {
            var uri = URI.create(text(config, "baseUrl"));
            if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                    || uri.getFragment() != null || uri.toString().contains("${")) throw invalid("请填写固定的 HTTP/HTTPS 基础地址，不包含认证、查询参数或片段");
        } catch (IllegalArgumentException failure) { throw invalid("HTTP 基础地址无效"); }
        if (!config.containsKey("headers")) config.put("headers", existing == null ? Map.of() : existing.getOrDefault("headers", Map.of()));
        var headers = object(config.get("headers"));
        if (headers.size() > 20) throw invalid("最多配置 20 个请求头");
        headers.forEach((key, value) -> {
            if (!key.matches("[A-Za-z0-9-]{1,64}") || Set.of("host", "content-length", "transfer-encoding", "connection").contains(key.toLowerCase(Locale.ROOT))
                    || !(value instanceof String s) || s.contains("\r") || s.contains("\n") || s.length() > 8192) throw invalid("请求头格式无效");
        });
        return config;
    }
    @Override public Map<String, Object> publicConnection(Map<String, Object> config) { return Map.of("baseUrl", config.get("baseUrl")); }
    @Override public boolean hasCredentials(Map<String, Object> config) { return !object(config.getOrDefault("headers", Map.of())).isEmpty(); }
    @Override public void validateOperation(Map<String, Object> definition) {
        keys(definition, "path", "method", "query", "responsePath", "timeoutMs", "pagination", "maxRetries", "retryIntervalMs", "idempotency");
        String path = text(definition, "path");
        if (path.startsWith("//") || path.contains(":") || path.contains("..") || path.contains("?") || path.contains("#") || path.contains("\\")) throw invalid("请求路径应为基础地址下的相对路径");
        try { OutboundHttpPath.requireRelativePath(path); }
        catch (IllegalArgumentException failure) { throw invalid("请求路径应为基础地址下的相对路径"); }
        if (!Set.of("GET", "POST").contains(String.valueOf(definition.getOrDefault("method", "GET")))) throw invalid("HTTP 操作仅支持 GET 或 POST");
        limit(definition, "timeoutMs", 5000, 1, 10000);
        int retries = limit(definition, "maxRetries", 0, 0, 2);
        limit(definition, "retryIntervalMs", 100, 10, 1000);
        if (definition.containsKey("idempotency")) {
            var policy = object(definition.get("idempotency")); keys(policy, "header", "inputField");
            String header = text(policy, "header");
            if (!header.matches("[A-Za-z0-9-]{1,64}") || Set.of("host", "content-length", "transfer-encoding", "connection", "content-type", "authorization", "cookie").contains(header.toLowerCase(Locale.ROOT))) throw invalid("幂等请求头名称无效");
            if (!text(policy, "inputField").matches("[A-Za-z_][A-Za-z0-9_]*")) throw invalid("幂等键需要绑定一个公开输入字段");
        }
        if (retries > 0 && "POST".equals(definition.getOrDefault("method", "GET")) && !definition.containsKey("idempotency")) throw invalid("POST 自动重试需要外部接口支持幂等请求头，并绑定稳定业务幂等键");
        object(definition.getOrDefault("query", Map.of())).forEach((key, value) -> { if (key.isBlank() || !(value instanceof String field) || !field.matches("[A-Za-z_][A-Za-z0-9_]*")) throw invalid("查询参数需要绑定输入字段"); });
        if (definition.containsKey("responsePath") && (!(definition.get("responsePath") instanceof String s) || !s.matches("[A-Za-z0-9_.]*"))) throw invalid("响应路径应为点号分隔的字段名");
        if (definition.containsKey("pagination")) {
            var pagination = object(definition.get("pagination")); keys(pagination, "cursorParameter", "nextCursorPath", "maxPages", "maxRecords");
            if (!"GET".equals(definition.getOrDefault("method", "GET"))) throw invalid("游标分页只支持 GET 查询");
            if (!text(pagination, "cursorParameter").matches("[A-Za-z_][A-Za-z0-9_]*") || !text(pagination, "nextCursorPath").matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) throw invalid("分页参数或游标路径无效");
            if (object(definition.getOrDefault("query", Map.of())).containsKey(pagination.get("cursorParameter"))) throw invalid("分页参数不能重复配置在普通查询参数中");
            limit(pagination, "maxPages", 5, 1, 10); limit(pagination, "maxRecords", 1000, 1, 1000);
        }
    }
    @Override public Object fetch(ConnectionSnapshot connection, Map<String, Object> definition, Map<String, Object> parameters, long timeoutMillis) {
        if (!concurrency.tryAcquire()) throw invalid("HTTP 查询并发已达上限，请稍后重试");
        try { return fetchBounded(connection, definition, parameters, timeoutMillis); }
        finally { concurrency.release(); }
    }
    private Object fetchBounded(ConnectionSnapshot connection, Map<String, Object> definition, Map<String, Object> parameters, long timeoutMillis) {
        if (timeoutMillis <= 0) throw invalid("执行预算已耗尽");
        validateOperation(definition);
        String base = text(connection.config(), "baseUrl"), path = text(definition, "path");
        var matcher = PARAMETER.matcher(path); var replaced = new StringBuilder();
        while (matcher.find()) {
            String value = parameter(parameters, matcher.group(1));
            if (value.equals(".") || value.equals("..")) throw invalid("路径参数不能为相对目录");
            matcher.appendReplacement(replaced, java.util.regex.Matcher.quoteReplacement(value));
        }
        matcher.appendTail(replaced);
        String target;
        try { target = OutboundHttpPath.withinBase(base, replaced.toString()); }
        catch (IllegalArgumentException failure) { throw invalid("请求路径应为基础地址下的相对路径"); }
        var query = new ArrayList<String>();
        object(definition.getOrDefault("query", Map.of())).forEach((key, field) -> query.add(encode(key) + "=" + parameter(parameters, String.valueOf(field))));
        if (!query.isEmpty()) target += "?" + String.join("&", query);
        String method = String.valueOf(definition.getOrDefault("method", "GET"));
        var config = new LinkedHashMap<String, Object>(); config.put("url", target); config.put("method", method);
        var headers = new LinkedHashMap<>(object(connection.config().getOrDefault("headers", Map.of())));
        if (definition.containsKey("idempotency")) {
            var policy = object(definition.get("idempotency"));
            Object key = parameters.get(text(policy, "inputField"));
            if (!(key instanceof String value) || !value.matches("[A-Za-z0-9_.:-]{1,200}")) throw invalid("幂等键需为 1–200 位字母、数字、点号、冒号、下划线或横线");
            String header = text(policy, "header"); headers.keySet().removeIf(name -> name.equalsIgnoreCase(header)); headers.put(header, key);
        }
        if ("POST".equals(method)) { headers.put("Content-Type", "application/json"); config.put("body", parameters); }
        config.put("headers", headers);
        try {
            long started = System.nanoTime(), budget = Math.min(timeoutMillis, limit(definition, "timeoutMs", 5000, 1, 10000));
            var pagination = definition.containsKey("pagination") ? object(definition.get("pagination")) : null;
            int maxPages = pagination == null ? 1 : limit(pagination, "maxPages", 5, 1, 10);
            var collected = new ArrayList<Object>(); var cursors = new HashSet<String>(); String cursor = null;
            for (int page = 0; page < maxPages; page++) {
                config.put("url", cursor == null ? target : target + (target.contains("?") ? "&" : "?") + encode(text(pagination, "cursorParameter")) + "=" + encode(cursor));
                long remaining = budget - java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                if (remaining <= 0) throw invalid("分页查询超时");
                Object response = requestWithRetry(config, definition, started, budget);
                Object data = field(response, String.valueOf(definition.getOrDefault("responsePath", "")), false);
                SampleSchema.checkBudget(data, 0);
                if (pagination == null) return data;
                if (!(data instanceof List<?> items)) throw invalid("分页响应字段必须是列表");
                collected.addAll(items);
                if (collected.size() > limit(pagination, "maxRecords", 1000, 1, 1000) || json.writeValueAsBytes(collected).length > 1_048_576) throw invalid("分页结果超过记录数或字节限制");
                Object next = field(response, text(pagination, "nextCursorPath"), true);
                if (next == null || "".equals(next)) return collected;
                if (!(next instanceof String || next instanceof Number) || String.valueOf(next).length() > 2048) throw invalid("分页游标格式无效");
                cursor = String.valueOf(next);
                if (!cursors.add(cursor)) throw invalid("外部接口返回重复游标");
            }
            throw invalid("分页数达到上限且仍有后续数据，请收紧查询范围");
        } catch (java.io.IOException failure) { throw new IllegalStateException("请求定义无效"); }
    }
    private Object requestWithRetry(Map<String, Object> config, Map<String, Object> definition, long started, long budget) throws java.io.IOException {
        int retries = limit(definition, "maxRetries", 0, 0, 2);
        String serialized = json.writeValueAsString(config);
        for (int attempt = 0; ; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw invalid("HTTP 操作已取消");
            long remaining = budget - java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            if (remaining <= 0) throw invalid("HTTP 操作累计超时");
            try { return handler.fetch(serialized, Map.of(), remaining); }
            catch (com.yicore.engine.runtime.error.ComponentProcessingFailure failure) {
                if (!failure.retryable() || attempt >= retries) throw failure;
                long interval = limit(definition, "retryIntervalMs", 100, 10, 1000);
                remaining = budget - java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                if (remaining <= interval) throw invalid("HTTP 操作剩余预算不足以重试");
                try { Thread.sleep(interval); }
                catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw invalid("HTTP 操作已取消"); }
            }
        }
    }
    private static Object field(Object value, String path, boolean optional) {
        if (path.isEmpty()) return value;
        for (String segment : path.split("\\.")) {
            if (!(value instanceof Map<?, ?> map) || !map.containsKey(segment)) {
                if (optional) return null;
                throw invalid("外部响应缺少声明字段");
            }
            value = map.get(segment);
        }
        return value;
    }
    @Override public void test(ConnectionSnapshot connection) { fetch(connection, Map.of("path", "/", "method", "GET", "timeoutMs", 3000), Map.of(), 3000); }
    private static String parameter(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) throw invalid("缺少标量请求参数");
        return encode(String.valueOf(value));
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }
}
