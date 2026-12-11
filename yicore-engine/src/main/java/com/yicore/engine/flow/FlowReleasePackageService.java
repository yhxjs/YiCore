/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable, content-addressed release package for one validated flow version and its dependency closure. */
@Service
public final class FlowReleasePackageService {
    private static final TypeReference<List<Map<String, String>>> DEPENDENCIES = new TypeReference<>() { };
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public FlowReleasePackageService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record ReleasePackage(String packageHash, int flowVersion, String compiledHash,
            String dependencyHash, List<Map<String, String>> dependencies) {
        public ReleasePackage {
            dependencies = dependencies.stream().map(Map::copyOf).toList();
        }
    }

    public String create(long flowId, int version, String compiledHash, String actor) {
        var manifests = jdbc.query("""
                SELECT dependencies_json FROM yc_flow_version
                WHERE chain_id = ? AND version_no = ? AND compiled_hash = ?
                """, (r, i) -> r.getString(1), flowId, version, compiledHash);
        if (manifests.size() != 1) throw new BizException(409, "流程发布依赖清单不存在或已变化");
        String manifest = manifests.getFirst();
        String dependencyHash = sha256(manifest);
        String packageHash = packageHash(flowId, version, compiledHash, dependencyHash);
        jdbc.update("""
                INSERT IGNORE INTO yc_flow_release_package
                    (chain_id, version_no, compiled_hash, dependency_hash, dependency_manifest_json, package_hash, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, flowId, version, compiledHash, dependencyHash, manifest, packageHash, actor);
        ReleasePackage existing = read(flowId, packageHash);
        if (existing.flowVersion() != version || !compiledHash.equals(existing.compiledHash())
                || !dependencyHash.equals(existing.dependencyHash()))
            throw new BizException(409, "同一流程版本的发布包内容已变化");
        return packageHash;
    }

    public ReleasePackage require(long flowId, String packageHash) {
        if (packageHash == null || !packageHash.matches("[0-9a-f]{64}"))
            throw new BizException(400, "发布包哈希无效");
        return read(flowId, packageHash);
    }

    private ReleasePackage read(long flowId, String packageHash) {
        var rows = jdbc.query("""
                SELECT version_no, compiled_hash, dependency_hash, dependency_manifest_json
                FROM yc_flow_release_package WHERE chain_id = ? AND package_hash = ?
                """, (r, i) -> new Stored(r.getInt(1), r.getString(2), r.getString(3), r.getString(4)), flowId, packageHash);
        if (rows.size() != 1) throw new BizException(404, "流程发布包不存在");
        Stored stored = rows.getFirst();
        String expectedDependencyHash = sha256(stored.manifest());
        if (!expectedDependencyHash.equals(stored.dependencyHash())
                || !packageHash(flowId, stored.version(), stored.compiledHash(), stored.dependencyHash()).equals(packageHash))
            throw new BizException(409, "发布包哈希校验失败");
        try {
            List<Map<String, String>> dependencies = json.readValue(stored.manifest(), DEPENDENCIES);
            if (dependencies == null) throw new BizException(409, "发布包依赖清单无效");
            return new ReleasePackage(packageHash, stored.version(), stored.compiledHash(),
                    stored.dependencyHash(), dependencies);
        } catch (java.io.IOException invalid) {
            throw new BizException(409, "发布包依赖清单无效");
        }
    }

    static String packageHash(long flowId, int version, String compiledHash, String dependencyHash) {
        return sha256(flowId + ":" + version + ":" + compiledHash + ":" + dependencyHash);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Objects.requireNonNull(text).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Stored(int version, String compiledHash, String dependencyHash, String manifest) { }
}
