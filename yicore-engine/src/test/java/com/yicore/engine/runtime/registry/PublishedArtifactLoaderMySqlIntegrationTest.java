/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Measures rows crossing the real mapper boundary, including unrequested historical versions. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
class PublishedArtifactLoaderMySqlIntegrationTest {
    private static Path serverRoot;
    private static Process server;
    private static String jdbcUrl;
    private static SqlSessionFactory sessions;
    private static final VersionQueryRows versionQueries = new VersionQueryRows();

    @BeforeAll
    static void startMysql() throws Exception {
        Path mysqld = locateMysqld();
        Assumptions.assumeTrue(mysqld != null, "MySQL 8 mysqld is required");
        serverRoot = Files.createTempDirectory("yicore-exact-artifact-mysql8-").toRealPath();
        Path data = Files.createDirectory(serverRoot.resolve("data"));
        Path log = serverRoot.resolve("mysqld.log");
        Path basedir = mysqld.getParent().getParent();
        Process initialize = new ProcessBuilder(mysqld.toString(), "--no-defaults", "--initialize-insecure",
                "--basedir=" + basedir, "--datadir=" + data)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertEquals(0, initialize.waitFor(), () -> readLog(log));
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        server = new ProcessBuilder(mysqld.toString(), "--no-defaults", "--basedir=" + basedir,
                "--datadir=" + data, "--bind-address=127.0.0.1", "--port=" + port,
                "--socket=" + serverRoot.resolve("mysqld.sock"), "--mysqlx=0",
                "--skip-log-bin", "--pid-file=" + serverRoot.resolve("mysqld.pid"))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        jdbcUrl = "jdbc:mysql://127.0.0.1:" + port + "/mysql?serverTimezone=UTC&allowMultiQueries=true";
        awaitServer(log);
        try (Connection connection = connection(); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("SELECT VERSION()")) {
                assertTrue(result.next());
                assertTrue(result.getString(1).startsWith("8."));
            }
            statement.execute("CREATE DATABASE yc_exact_artifact_contract");
            statement.execute("USE yc_exact_artifact_contract");
            Path root = Path.of(System.getProperty("basedir")).toAbsolutePath().getParent();
            String schema = Files.readString(root.resolve(
                    "yicore-server/src/main/resources/db/migration/V1__current_schema.sql"));
            for (String table : List.of("yc_chain_version", "yc_chain", "yc_script_version", "yc_script")) {
                int start = schema.indexOf("CREATE TABLE `" + table + "`");
                statement.execute(schema.substring(start, schema.indexOf(';', start) + 1));
            }
        }
        jdbcUrl = jdbcUrl.replace("/mysql?", "/yc_exact_artifact_contract?");
        seedHistory();
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(),
                new DriverManagerDataSource(jdbcUrl, "root", "")));
        configuration.addInterceptor(versionQueries);
        configuration.addMapper(YcChainMapper.class);
        configuration.addMapper(YcChainVersionMapper.class);
        configuration.addMapper(YcScriptMapper.class);
        configuration.addMapper(YcScriptVersionMapper.class);
        sessions = new MybatisSqlSessionFactoryBuilder().build(configuration);
    }

    @AfterAll
    static void stopMysql() throws Exception {
        if (server != null) {
            try (Connection connection = connection(); var statement = connection.createStatement()) {
                statement.execute("SHUTDOWN");
            } catch (SQLException ignored) {
                // MySQL closes the connection while shutting down.
            }
            if (!server.waitFor(5, TimeUnit.SECONDS)) {
                server.destroyForcibly();
                server.waitFor(5, TimeUnit.SECONDS);
            }
        }
        if (serverRoot != null && Files.exists(serverRoot)) {
            try (var paths = Files.walk(serverRoot)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void selectedPayloadRowsFollowExactRequestPairsRatherThanHistoryOrCrossProduct() {
        try (SqlSession session = sessions.openSession()) {
            PublishedArtifactLoader loader = loader(session);
            versionQueries.rows.clear();
            var chains = loader.loadChains(List.of(new ChainArtifactKey("orders", "1"),
                    new ChainArtifactKey("payments", "2"), new ChainArtifactKey("orders", "1")));
            assertEquals(2, chains.size());
            assertEquals("orders", chains.get(new ChainArtifactKey("orders", "1")).document().chain().code());
            assertEquals(List.of(2), versionQueries.rows, "only the two exact chain rows may leave MySQL");

            versionQueries.rows.clear();
            var scripts = loader.loadScripts(List.of(new ScriptArtifactKey("calc", "1"),
                    new ScriptArtifactKey("rule", "2"), new ScriptArtifactKey("calc", "1")));
            assertEquals(2, scripts.size());
            assertEquals("return 2", scripts.get(new ScriptArtifactKey("rule", "2")).source());
            assertEquals(List.of(2), versionQueries.rows, "only the two exact script rows may leave MySQL");
        }
    }

    @Test
    void largeRequestUsesBoundedQueriesAndReturnsEveryRequestedArtifact() {
        try (SqlSession session = sessions.openSession()) {
            PublishedArtifactLoader loader = loader(session);
            versionQueries.rows.clear();
            assertEquals(401, loader.loadChains(IntStream.rangeClosed(1, 401)
                    .mapToObj(version -> new ChainArtifactKey("orders", Integer.toString(version))).toList()).size());
            assertBoundedRows();

            versionQueries.rows.clear();
            assertEquals(401, loader.loadScripts(IntStream.rangeClosed(1, 401)
                    .mapToObj(version -> new ScriptArtifactKey("calc", Integer.toString(version))).toList()).size());
            assertBoundedRows();
        }
    }

    @Test
    void exactBatchStillRejectsCorruptChainIdentityAndScriptHash() throws Exception {
        try (Connection connection = connection();
             var chain = connection.prepareStatement("UPDATE yc_chain_version SET ir_json=? WHERE chain_id=10 AND version_no=501");
             var statement = connection.createStatement()) {
            chain.setString(1, StrictIrFixtures.ir("wrong", "501"));
            chain.executeUpdate();
            statement.executeUpdate("UPDATE yc_script_version SET source_hash='wrong' WHERE script_id=10 AND version_no=501");
        }
        try (SqlSession session = sessions.openSession()) {
            PublishedArtifactLoader loader = loader(session);
            assertThrows(EnginePlatformException.class,
                    () -> loader.loadChains(List.of(new ChainArtifactKey("orders", "501"))));
            assertThrows(EnginePlatformException.class,
                    () -> loader.loadScripts(List.of(new ScriptArtifactKey("calc", "501"))));
        }
    }

    private static void assertBoundedRows() {
        assertEquals(401, versionQueries.rows.stream().mapToInt(Integer::intValue).sum());
        assertTrue(versionQueries.rows.size() > 1 && versionQueries.rows.size() < 10);
        assertTrue(versionQueries.rows.stream().allMatch(size -> size > 0 && size <= 200));
    }

    private static PublishedArtifactLoader loader(SqlSession session) {
        return new PublishedArtifactLoader(session.getMapper(YcChainMapper.class),
                session.getMapper(YcChainVersionMapper.class), session.getMapper(YcScriptMapper.class),
                session.getMapper(YcScriptVersionMapper.class));
    }

    private static void seedHistory() throws Exception {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try (var chains = connection.prepareStatement("INSERT INTO yc_chain_version "
                    + "(id,chain_id,version_no,action,ir_json,ir_schema_version,compiled_hash) VALUES (?,?,?,'PUBLISH',?,'1.1',?)");
                 var scripts = connection.prepareStatement("INSERT INTO yc_script_version "
                         + "(id,script_id,version_no,action,language,source,source_hash) VALUES (?,?,?,'PUBLISH','groovy',?,?)")) {
                for (long id : List.of(10L, 20L)) {
                    for (int version = 1; version <= 501; version++) {
                        chains.setLong(1, id * 1000 + version);
                        chains.setLong(2, id);
                        chains.setInt(3, version);
                        chains.setString(4, StrictIrFixtures.ir(id == 10 ? "orders" : "payments", Integer.toString(version)));
                        chains.setString(5, "a".repeat(64));
                        chains.addBatch();
                        String source = "return " + version;
                        scripts.setLong(1, id * 1000 + version);
                        scripts.setLong(2, id);
                        scripts.setInt(3, version);
                        scripts.setString(4, source);
                        scripts.setString(5, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                                .digest(source.getBytes(StandardCharsets.UTF_8))));
                        scripts.addBatch();
                    }
                }
                chains.executeBatch();
                scripts.executeBatch();
            }
            try (var statement = connection.createStatement()) {
                for (long id : List.of(10L, 20L)) {
                    statement.executeUpdate("INSERT INTO yc_chain (id,chain_name,ir_json,ir_schema_version,compiled_hash,draft_version_no) "
                            + "VALUES (" + id + ",'" + (id == 10 ? "orders" : "payments") + "','{}','1.1','" + "a".repeat(64) + "',1)");
                    statement.executeUpdate("INSERT INTO yc_script (id,script_code,language,script_data,source_hash,draft_version_no) "
                            + "VALUES (" + id + ",'" + (id == 10 ? "calc" : "rule") + "','groovy','return 1','" + "a".repeat(64) + "',1)");
                }
            }
            connection.commit();
        }
    }

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    public static final class VersionQueryRows implements Interceptor {
        private final List<Integer> rows = new ArrayList<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            Object result = invocation.proceed();
            String id = ((MappedStatement) invocation.getArgs()[0]).getId();
            if (id.equals(YcChainVersionMapper.class.getName() + ".selectList")
                    || id.equals(YcScriptVersionMapper.class.getName() + ".selectList")) {
                rows.add(((List<?>) result).size());
            }
            return result;
        }
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, "root", "");
    }

    private static void awaitServer(Path log) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        SQLException last = null;
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new IllegalStateException("MySQL exited during startup: " + readLog(log));
            }
            try (Connection ignored = connection()) {
                return;
            } catch (SQLException failure) {
                last = failure;
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("MySQL did not start: " + readLog(log), last);
    }

    private static Path locateMysqld() {
        String explicit = System.getProperty("yicore.test.mysqld");
        if (explicit != null && Files.isRegularFile(Path.of(explicit))) {
            return Path.of(explicit).toAbsolutePath();
        }
        String executable = System.getProperty("os.name").startsWith("Windows") ? "mysqld.exe" : "mysqld";
        for (String entry : System.getenv("PATH").split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(entry).resolve(executable);
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath();
            }
        }
        return null;
    }

    private static String readLog(Path log) {
        try {
            return Files.exists(log) ? Files.readString(log) : "";
        } catch (IOException failure) {
            return failure.getMessage();
        }
    }
}
