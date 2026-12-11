/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedCaseInsensitiveMap;

import java.sql.ResultSetMetaData;

import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在显式提供的独立连接上执行有界只读查询。
 *
 * <p>ds_config：{"sql":"select ... where x=${p}","single":true}。
 * 返回完整行列表；列标签必须唯一（忽略大小写），重复时即使结果为空也拒绝。
 * 单行模式由数据操作限制为最多一行。
 * 列表最多返回 1000 行，可通过 maxRows 设置更小的上限；超限时拒绝返回。
 * 单列最多 1 MiB，Plain JSON 结果最多 8 MiB；maxColumnBytes/maxResultBytes 仅可降低上限。
 * 占位符 ${p} 以预编译参数注入，避免注入风险。</p>
 *
 */
public class SqlDataSourceHandler {

    private static final int MAX_ROWS = 1_000;
    private static final int MAX_COLUMN_BYTES = 1024 * 1024;
    private static final int MAX_RESULT_BYTES = 8 * 1024 * 1024;
    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
            "mysql", "sys", "information_schema", "performance_schema");
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");

    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    public SqlDataSourceHandler(ObjectMapper objectMapper,
                                JdbcTemplate jdbcTemplate) {
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @SuppressWarnings("unchecked")
    public Object fetch(
            String dsConfig,
            Map<String, Object> params,
            long timeoutMillis
    ) {
        if (jdbcTemplate == null) {
            throw configuration(null);
        }
        if (StringUtils.isBlank(dsConfig)) {
            throw configuration(null);
        }
        Map<String, Object> cfg;
        String sql;
        List<Object> args = new ArrayList<>();
        int maxRows;
        int maxColumnBytes;
        int maxResultBytes;
        try {
            cfg = objectMapper.readValue(dsConfig, Map.class);
            Object sqlValue = cfg.get("sql");
            if (!(sqlValue instanceof String rawSql) || StringUtils.isBlank(rawSql)) {
                throw configuration(null);
            }
            maxRows = readLimit(cfg, "maxRows", MAX_ROWS);
            maxColumnBytes = readLimit(cfg, "maxColumnBytes", MAX_COLUMN_BYTES);
            maxResultBytes = readLimit(cfg, "maxResultBytes", MAX_RESULT_BYTES);
            sql = bindParams(rawSql, params, args);
        } catch (ComponentProcessingFailure failure) {
            throw failure;
        } catch (Exception failure) {
            throw configuration(failure);
        }

        validateReadOnlyQuery(sql);

        try {
            return jdbcTemplate.query(
                    sql,
                    statement -> {
                        new ArgumentPreparedStatementSetter(args.toArray()).setValues(statement);
                        statement.setMaxRows(maxRows + 1);
                        // The connector uses MySQL. Default forward-only/read-only prepared
                        // statements plus this Connector/J sentinel stream rows without buffering
                        // the whole result set; a positive fetch size alone does not enable it.
                        statement.setFetchSize(Integer.MIN_VALUE);
                        if (timeoutMillis > 0) {
                            int seconds = Math.toIntExact(Math.max(
                                    1L, Math.ceilDiv(timeoutMillis, 1_000L)));
                            statement.setQueryTimeout(seconds);
                        }
                    }, resultSet -> {
                        ResultSetMetaData metadata = resultSet.getMetaData();
                        List<String> labels = new ArrayList<>();
                        Map<String, Boolean> uniqueLabels = new LinkedCaseInsensitiveMap<>(java.util.Locale.ROOT);
                        for (int column = 1; column <= metadata.getColumnCount(); column++) {
                            String label = metadata.getColumnLabel(column);
                            if (label == null || label.isEmpty()) label = metadata.getColumnName(column);
                            if (uniqueLabels.putIfAbsent(label, true) != null)
                                throw configuration(new IllegalArgumentException("SQL result column labels must be unique; use explicit AS aliases"));
                            labels.add(label);
                        }
                        SqlResultReader reader = new SqlResultReader(maxColumnBytes, maxResultBytes);
                        reader.addResultBytes(2); // JSON array brackets
                        List<Map<String, Object>> rows = new ArrayList<>();
                        while (resultSet.next()) {
                            if (rows.size() == maxRows) {
                                throw failure(ComponentFailureKind.EXECUTION, false,
                                        new IllegalStateException("SQL data source row limit exceeded"));
                            }
                            reader.addResultBytes(rows.isEmpty() ? 2 : 3); // row braces and separator
                            Map<String, Object> row = new LinkedCaseInsensitiveMap<>(java.util.Locale.ROOT);
                            for (int column = 1; column <= labels.size(); column++) {
                                String label = labels.get(column - 1);
                                reader.addResultBytes(column == 1 ? 1 : 2); // colon and separator
                                reader.addJsonStringBytes(label);
                                row.put(label, reader.readColumn(resultSet, column));
                            }
                            rows.add(row);
                        }
                        return rows;
                    });
        } catch (ComponentProcessingFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw execution(failure);
        }
    }

    private static int readLimit(Map<String, Object> config, String key, int hardLimit) {
        if (!config.containsKey(key)) {
            return hardLimit;
        }
        if (!(config.get(key) instanceof Integer value) || value < 1 || value > hardLimit) {
            throw configuration(null);
        }
        return value;
    }

    /**
     * SQL 操作必须限制为只读查询：
     * 拒绝多语句（分号），AST 最外层必须是 SELECT（含只读 WITH）；拒绝 SELECT ... INTO
     * OUTFILE/DUMPFILE（平台账号若有 FILE 权限可在 DB 服务器写文件）与
     * FOR UPDATE（长持行锁）。同时拒绝平台库敏感表与系统库：管理账号哈希
     * （yc_user）、连接密文（yc_connection）、交互私钥（yc_interaction_own_key）
     * 等不应经 SQL 数据源被任何链作者读取，系统库（information_schema 等）同理。
     * 字面量中出现这些关键词会被保守拒绝（fail-closed），需要时改用参数绑定表达。
     */
    private static final java.util.regex.Pattern FORBIDDEN_SQL_PATTERN =
            java.util.regex.Pattern.compile(
                    "into\\s+(?:outfile|dumpfile)"
                            + "|for\\s+update(?:\\s|$)"
                            + "|\\binformation_schema\\b|\\bperformance_schema\\b"
                            + "|\\bmysql\\s*\\.|\\bsys\\s*\\."
                            + "|\\byc_user|\\byc_role|\\byc_permission|\\byc_menu|\\byc_connection|\\byc_sys_config|\\byc_interaction",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    // Quoted/schema-qualified function names are included. Like the table policy above,
    // matching inside literals is deliberately conservative; bind such data as parameters.
    private static final Pattern FORBIDDEN_SESSION_PATTERN = Pattern.compile(
            "\\b(?:get_lock|release_lock|release_all_locks|service_get_read_locks"
                    + "|service_get_write_locks|service_release_locks|sleep|benchmark|load_file)"
                    + "[`\\\"]?\\s*\\("
                    + "|\\blast_insert_id[`\\\"]?\\s*\\(\\s*[^\\s)]"
                    + "|:=|\\binto\\s+@",
            Pattern.CASE_INSENSITIVE);

    public static void validateReadOnlyQuery(String sql) {
        String normalized = sql.trim();
        if (normalized.endsWith(";")
                || normalized.indexOf(';') >= 0
                || normalized.indexOf("--") >= 0
                || normalized.indexOf('#') >= 0
                || normalized.indexOf("/*") >= 0) {
            throw configuration(null);
        }
        String lower = normalized.toLowerCase(java.util.Locale.ROOT);
        if (FORBIDDEN_SQL_PATTERN.matcher(lower).find()
                || FORBIDDEN_SESSION_PATTERN.matcher(normalized).find()) {
            throw configuration(null);
        }
        try {
            // WITH may precede UPDATE/DELETE; the outer AST must be a query.
            var statement = CCJSqlParserUtil.parse(normalized);
            if (!(statement instanceof Select)) {
                throw configuration(null);
            }
            // Inspect semantic identifiers, including quoted names inside CTEs and subqueries.
            new TablesNamesFinder<Void>() {
                @Override
                public <S> Void visit(Table table, S context) {
                    if (isSystemSchema(table.getUnquotedSchemaName())
                            || isSystemSchema(table.getUnquotedDatabaseName())) {
                        throw configuration(null);
                    }
                    return super.visit(table, context);
                }
            }.getTables(statement);
        } catch (JSQLParserException failure) {
            throw configuration(failure);
        }
    }

    private static boolean isSystemSchema(String schema) {
        return schema != null && SYSTEM_SCHEMAS.contains(schema.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * 仅将简单标识符 ${key} 替换为 JDBC 参数，参数值不再解释。
     * 用户 SQL 不经 MyBatis/OGNL；不能把这里改成表达式或字符串求值。
     */
    private String bindParams(String sql, Map<String, Object> params, List<Object> args) {
        Map<String, Object> values = params == null ? Map.of() : params;
        Matcher matcher = PLACEHOLDER.matcher(sql);
        StringBuffer bound = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1);
            if (!values.containsKey(key)) {
                throw configuration(null);
            }
            args.add(values.get(key));
            matcher.appendReplacement(bound, "?");
        }
        matcher.appendTail(bound);
        if (bound.indexOf("${") >= 0) {
            throw configuration(null);
        }
        return bound.toString();
    }

    private static ComponentProcessingFailure execution(RuntimeException cause) {
        if (cause instanceof BadSqlGrammarException) {
            return failure(ComponentFailureKind.CONFIGURATION, false, cause);
        }
        boolean retryable = cause instanceof TransientDataAccessException
                || cause instanceof RecoverableDataAccessException
                || hasRetryableSqlCause(cause);
        return failure(ComponentFailureKind.EXECUTION, retryable, cause);
    }

    private static boolean hasRetryableSqlCause(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure;
             cause != null && visited.add(cause);
             cause = cause.getCause()) {
            if (cause instanceof SQLTransientException || cause instanceof SQLRecoverableException) {
                return true;
            }
        }
        return false;
    }

    private static ComponentProcessingFailure configuration(Throwable cause) {
        return failure(ComponentFailureKind.CONFIGURATION, false, cause);
    }

    private static ComponentProcessingFailure failure(
            ComponentFailureKind kind,
            boolean retryable,
            Throwable cause
    ) {
        return new ComponentProcessingFailure(kind, retryable, cause);
    }
}
