/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Backup and recovery use only schemas created by this test, never the configured application schema. */
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@EnabledIfSystemProperty(named = "yicore.mysql.tools", matches = ".+")
class VisualDatabaseRecoveryMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33309/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    @TempDir Path temporary;

    @Test void restoresCurrentSchemaWithoutChangingCredentialsOrVersionBytes() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String source = "yc_backup_" + suffix, restored = "yc_restore_" + suffix;
        var root = jdbc("");
        String password = new BCryptPasswordEncoder().encode("fixture-only-passphrase");
        String ir = "{\"schemaVersion\":\"1.1\",\"chain\":{\"code\":\"recovery\"}}";
        String document = "{\"documentVersion\":\"2.0\",\"nodes\":[],\"edges\":[]}";
        String hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(ir.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        try {
            for (String schema : List.of(source, restored)) root.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4");
            migrate(source);
            var current = jdbc(source);
            current.update("INSERT INTO yc_user(id, username, password_hash, token_version) VALUES (771, 'recovery-admin', ?, 9)", password);
            current.update("INSERT INTO yc_user_role(user_id, role_id) VALUES (771, 1)");
            current.update("INSERT INTO yc_chain_version(id, chain_id, version_no, action, ir_json, ir_schema_version, compiled_hash, create_by) VALUES (772, 773, 1, 'CREATE', ?, '1.1', ?, 'recovery-admin')", ir, hash);
            current.update("INSERT INTO yc_chain(id, chain_name, ir_json, ir_schema_version, compiled_hash, draft_version_no, published_version_no, create_by) VALUES (773, 'recovery', ?, '1.1', ?, 1, 1, 'recovery-admin')", ir, hash);
            current.update("INSERT INTO yc_chain_draft(id, chain_code, display_name, document_json, document_hash, create_by) VALUES (773, 'recovery', 'Recovery', ?, ?, 771)", document, hash);
            current.update("INSERT INTO yc_flow_version(chain_id, version_no, draft_revision, display_name, document_json, document_hash, compiler_version, compiled_hash, node_map_json, dependencies_json) VALUES (773, 1, 1, 'Recovery', ?, ?, '1', ?, '{}', '[]')", document, hash, hash);
            Path backup = temporary.resolve("current-schema.sql");
            var dump = client("mysqldump", source, "--single-transaction", "--routines", "--triggers", "--set-gtid-purged=OFF", "--no-tablespaces", "--default-character-set=utf8mb4");
            dump.redirectOutput(backup.toFile()); run(dump);
            assertTrue(Files.size(backup) > 1000);
            byte[] bytes = Files.readAllBytes(backup);
            var restore = client("mysql", restored, "--default-character-set=utf8mb4"); restore.redirectInput(backup.toFile()); run(restore);
            var recovered = jdbc(restored);
            Flyway.configure().dataSource(URL + restored + OPTIONS, USER, PASSWORD).locations("classpath:db/migration").load().validate();
            assertEquals("1", recovered.queryForObject("SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1", String.class));
            assertEquals(password, recovered.queryForObject("SELECT password_hash FROM yc_user WHERE id = 771", String.class));
            assertTrue(new BCryptPasswordEncoder().matches("fixture-only-passphrase", password));
            assertEquals(9L, recovered.queryForObject("SELECT token_version FROM yc_user WHERE id = 771", Long.class));
            assertEquals(1L, recovered.queryForObject("SELECT role_id FROM yc_user_role WHERE user_id = 771", Long.class));
            assertEquals(ir, recovered.queryForObject("SELECT ir_json FROM yc_chain_version WHERE id = 772", String.class));
            assertEquals(hash, recovered.queryForObject("SELECT compiled_hash FROM yc_chain_version WHERE id = 772", String.class));
            assertEquals(document, recovered.queryForObject("SELECT document_json FROM yc_flow_version WHERE chain_id = 773", String.class));
            assertEquals(hash, recovered.queryForObject("SELECT document_hash FROM yc_chain_draft WHERE id = 773", String.class));
            assertArrayEquals(bytes, Files.readAllBytes(backup));
        } finally {
            for (String schema : List.of(source, restored)) root.execute("DROP DATABASE IF EXISTS " + schema);
        }
    }
    private JdbcTemplate jdbc(String schema) { return new JdbcTemplate(new DriverManagerDataSource(URL + schema + OPTIONS, USER, PASSWORD)); }
    private void migrate(String schema) { Flyway.configure().dataSource(URL + schema + OPTIONS, USER, PASSWORD).locations("classpath:db/migration").load().migrate(); }
    private ProcessBuilder client(String executable, String schema, String... options) {
        var address = URI.create(URL.substring(5));
        Path directory = Path.of(System.getProperty("yicore.mysql.tools"));
        String suffix = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        var command = new ArrayList<>(List.of(directory.resolve(executable + suffix).toString(), "--no-defaults", "--protocol=TCP", "--host=" + address.getHost(), "--port=" + (address.getPort() > 0 ? address.getPort() : 3306), "--user=" + USER));
        command.addAll(List.of(options)); command.add(schema);
        var process = new ProcessBuilder(command);
        process.environment().put("MYSQL_PWD", PASSWORD);
        process.redirectError(temporary.resolve(executable + ".stderr").toFile());
        process.redirectOutput(temporary.resolve(executable + ".stdout").toFile());
        return process;
    }
    private void run(ProcessBuilder builder) throws Exception {
        var process = builder.start();
        try { assertTrue(process.waitFor(45, TimeUnit.SECONDS), "MySQL backup/restore timed out"); assertEquals(0, process.exitValue(), "MySQL backup/restore failed; check isolated temporary stderr"); }
        finally { if (process.isAlive()) process.destroyForcibly(); }
    }
}
