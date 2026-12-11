/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.dataaccess;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yicore.common.exception.BizException;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.value.PlainJsonValues;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;
import static com.yicore.engine.dataaccess.DataAccessModels.*;

/** Private definitions are loaded by the engine; HTTP APIs project only OperationContract. */
@Repository
public class DataOperationRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public DataOperationRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc; this.json = json.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }
    public record Artifact(long id, String code, int version, String name, String description, ConnectorType type,
            Long connectionId, Map<String, Object> definition, FieldSchema input, FieldSchema output, String hash) {
        public Artifact { definition = PlainJsonValues.immutableMapCopy(definition); }
        @Override public String toString() { return "DataOperation[" + code + "@" + version + "]"; }
        public OperationContract contract(Set<String> permissions) {
            return new OperationContract(Long.toString(id), code, name, description, type, version, hash,
                    input.definition(), output.definition(), permissions);
        }
    }
    public Artifact require(String code, int version) {
        var rows = jdbc.query("""
                SELECT o.id, o.operation_code, v.* FROM yc_data_operation o JOIN yc_data_operation_version v ON v.operation_id = o.id
                WHERE o.operation_code = ? AND v.version_no = ? AND o.enabled = 1 AND o.del_flag = '0'
                """, (r, i) -> new Artifact(r.getLong("id"), r.getString("operation_code"), r.getInt("version_no"),
                r.getString("operation_name"), r.getString("description"), ConnectorType.valueOf(r.getString("connector_type")),
                r.getObject("connection_id", Long.class), read(r.getString("definition_json")), new FieldSchema(read(r.getString("input_schema_json"))),
                new FieldSchema(read(r.getString("output_schema_json"))), r.getString("definition_hash")), code, version);
        if (rows.isEmpty()) throw new BizException(409, "数据操作版本不可用");
        var result = rows.getFirst();
        if (!result.hash().equals(hash(result.type(), result.connectionId(), result.definition(), result.input().definition(), result.output().definition()))) {
            throw new BizException(409, "数据操作版本完整性校验失败");
        }
        return result;
    }
    public Artifact require(Map<String, Object> config) {
        ConnectorValues.keys(config, "operationCode", "operationVersion", "definitionHash", "source");
        String code = ConnectorValues.text(config, "operationCode");
        int version = ConnectorValues.limit(config, "operationVersion", 0, 1, Integer.MAX_VALUE);
        var result = require(code, version);
        if (!result.hash().equals(config.get("definitionHash"))) throw new BizException(409, "数据操作版本哈希不匹配");
        return result;
    }
    String hash(ConnectorType type, Long connectionId, Map<String, Object> definition, Map<String, Object> input, Map<String, Object> output) {
        var content = new LinkedHashMap<String, Object>(); content.put("type", type.name()); content.put("connectionId", connectionId);
        content.put("definition", definition); content.put("inputSchema", input); content.put("outputSchema", output);
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(write(content).getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
    String write(Object value) {
        try { return json.writeValueAsString(value); } catch (java.io.IOException failure) { throw new IllegalArgumentException("数据操作配置无法序列化"); }
    }
    Map<String, Object> read(String value) {
        try { return json.readValue(value, new TypeReference<Map<String, Object>>() { }); }
        catch (java.io.IOException failure) { throw new IllegalStateException("数据操作配置无法读取"); }
    }
}
