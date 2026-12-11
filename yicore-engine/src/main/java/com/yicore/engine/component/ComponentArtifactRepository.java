/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.runtime.compile.ComponentDefinition;
import com.yicore.runtime.compile.ComponentInvocation;
import com.yicore.runtime.contract.FieldSchema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.Map;

/** Reads exact published versions; the current draft and latest pointer are not eligibility checks. */
@Repository
public class ComponentArtifactRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PublishedArtifactLoader artifacts;

    public ComponentArtifactRepository(JdbcTemplate jdbc, ObjectMapper json, PublishedArtifactLoader artifacts) {
        this.jdbc = jdbc; this.json = json; this.artifacts = artifacts;
    }

    public ComponentDefinition resolve(String code, String version) {
        if (code == null || version == null || !version.matches("[1-9][0-9]{0,8}")) return null;
        var rows = jdbc.query("""
                SELECT c.component_code, v.*, ch.chain_name FROM yc_component c
                JOIN yc_component_version v ON v.component_id = c.id AND v.version_no = ?
                JOIN yc_chain ch ON ch.id = v.implementation_chain_id AND ch.del_flag = '0'
                WHERE c.component_code = ? AND c.enabled = 1 AND c.del_flag = '0' AND v.status IN ('PUBLISHED', 'RETIRED', 'REVOKED')
                """, (rs, index) -> new Artifact(rs.getString("component_code"), rs.getInt("version_no"),
                        rs.getString("input_schema_json"), rs.getString("output_schema_json"), rs.getString("chain_name"),
                        rs.getInt("implementation_version_no"), rs.getString("implementation_hash")), Integer.parseInt(version), code);
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        var implementation = artifacts.loadChain(row.chain(), row.implementationVersion(), row.hash());
        if (implementation == null) throw new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, "组件实现版本不可用");
        return new ComponentDefinition(new ComponentInvocation(row.code(), Integer.toString(row.version()),
                new FieldSchema(schema(row.input())), new FieldSchema(schema(row.output()))), implementation.document());
    }

    public Map<String, Object> schema(String text) {
        try { return json.readValue(text, new TypeReference<Map<String, Object>>() { }); }
        catch (java.io.IOException failure) { throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED, "字段契约无效"); }
    }

    public java.util.List<com.yicore.engine.runtime.registry.ChainArtifactKey> publishedImplementations() {
        return jdbc.query("""
                SELECT DISTINCT ch.chain_name, v.implementation_version_no
                FROM yc_component c JOIN yc_component_version v ON v.component_id = c.id
                JOIN yc_chain ch ON ch.id = v.implementation_chain_id AND ch.del_flag = '0'
                WHERE c.enabled = 1 AND c.del_flag = '0' AND v.status IN ('PUBLISHED', 'RETIRED', 'REVOKED')
                """, (rs, index) -> new com.yicore.engine.runtime.registry.ChainArtifactKey(
                rs.getString(1), Integer.toString(rs.getInt(2))));
    }

    private record Artifact(String code, int version, String input, String output, String chain, int implementationVersion, String hash) { }

    public void requireAuthoringReferences(com.yicore.runtime.ir.NodeDefinition node, String ownerCode) {
        if (node == null) return;
        if (node.componentRef() != null) requireAuthoringReference(node.componentRef().code(), Integer.parseInt(node.componentRef().version()), ownerCode);
        node.children().forEach(child -> requireAuthoringReferences(child, ownerCode));
        node.cases().values().forEach(child -> requireAuthoringReferences(child, ownerCode));
        for (var child : java.util.Arrays.asList(node.body(), node.condition(), node.thenBranch(), node.elseBranch(), node.catchBody(), node.finallyBody(), node.defaultCase())) requireAuthoringReferences(child, ownerCode);
    }

    public void requireAuthoringReference(String code, int version, String ownerCode) {
        var states = jdbc.queryForList("SELECT v.status FROM yc_component_version v JOIN yc_component c ON c.id = v.component_id WHERE c.component_code = ? AND v.version_no = ?", String.class, code, version);
        if (states.isEmpty() || states.getFirst().equals("REVOKED")) throw new com.yicore.common.exception.BizException(400, "组件版本已撤销或不可用");
        if (states.getFirst().equals("RETIRED") && jdbc.queryForObject("SELECT COUNT(*) FROM yc_ref_index r JOIN yc_chain c ON c.id = r.chain_id WHERE c.chain_name = ? AND r.ref_type = 'COMPONENT_REF' AND r.ref_key = ?", Long.class, ownerCode, code + "@" + version) == 0)
            throw new com.yicore.common.exception.BizException(400, "组件版本已退役，不允许新增引用；原流程仍可使用固定版本");
    }
}
