/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.api.gateway.GatewayProtocol;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.function.Consumer;

/** Dependency closure of the actual compiled release, including private implementation dependencies. */
@Service
public final class ReleaseDependencies {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final PublishedArtifactLoader artifacts;
    private final JdbcTemplate jdbc;
    private final ScriptWorkerIdentity workerIdentity;
    public ReleaseDependencies(PublishedArtifactLoader artifacts, JdbcTemplate jdbc, ScriptWorkerIdentity workerIdentity) {
        this.artifacts = artifacts; this.jdbc = jdbc; this.workerIdentity = workerIdentity;
    }
    public List<Map<String, String>> describe(CompiledChain chain) {
        return describe(chain, new HashMap<>());
    }
    private List<Map<String, String>> describe(CompiledChain chain, Map<ScriptArtifactKey, PublishedScriptArtifact> scripts) {
        var entries = new LinkedHashMap<String, Map<String, String>>();
        walk(chain.root(), node -> {
            if (node.childChain() != null) add(entries, Map.of("kind", "CHAIN", "code", node.childChain().code(), "version", node.childChain().version(), "hash", node.childChain().semanticHash()));
            if (node.componentInvocation() != null) add(entries, Map.of("kind", "COMPONENT", "code", node.componentInvocation().code(), "version", node.componentInvocation().version(), "implementationHash", node.childChain().semanticHash()));
            if (node.scriptRef() != null) {
                var key = new ScriptArtifactKey(node.scriptRef().scriptCode(), node.scriptRef().version());
                var script = scripts.computeIfAbsent(key, ref -> artifacts.loadScript(ref.scriptCode(), ref.version()));
                if (script == null) throw new BizException(400, "脚本依赖版本不可用");
                add(entries, Map.of("kind", "SCRIPT", "code", script.scriptCode(), "version", script.version(), "hash", script.sourceHash(), "libraryVersion", node.scriptRef().functionLibraryVersion()));
                if (!entries.containsKey("WORKER:script-worker@artifact-sha256")) {
                    add(entries, Map.of("kind", "WORKER", "code", "script-worker", "version", "artifact-sha256", "hash", workerIdentity.fingerprint()));
                    addArtifact(entries, "script-host", com.yicore.script.host.ScriptHostExecutor.class);
                    addArtifact(entries, "script-api", com.yicore.script.api.launch.WorkerLauncher.class);
                }
            }
            if (node.component() != null) add(entries, Map.of("kind", "PLUGIN", "code", node.componentCode(), "version", "artifact-sha256", "hash", fingerprint(node.component().getClass())));
            if ("dataOperation".equals(node.componentCode())) add(entries, Map.of("kind", "DATA_OPERATION", "code", String.valueOf(node.config().get("operationCode")), "version", String.valueOf(node.config().get("operationVersion")), "hash", String.valueOf(node.config().get("definitionHash"))));
            if ("actionTrigger".equals(node.componentCode())) add(entries, Map.of("kind", "GATEWAY_ACTION",
                    "code", node.config().get("subjectCode") + "/" + node.config().get("actionCode"),
                    "version", actionContractHash(node), "hash", actionContractHash(node)));
            transforms(node.config(), entries);
        });
        add(entries, Map.of("kind", "RUNTIME", "code", "tree-runtime", "version", "artifact-sha256", "hash", fingerprint(com.yicore.runtime.execute.TreeChainRuntime.class)));
        addArtifact(entries, "engine", ReleaseDependencies.class);
        addArtifact(entries, "common", BizException.class);
        addArtifact(entries, "api", com.yicore.api.gateway.GatewayProtocol.class);
        add(entries, Map.of("kind", "BUILD", "code", "runtime-classpath", "version", "sha256", "hash", ArtifactFingerprint.runtime()));
        return List.copyOf(entries.values());
    }
    /** Admission check is outside Runtime. Running invocations retain their pinned release. */
    public void requireExecutable(CompiledChain chain) {
        requireExecutable(chain, true);
    }
    public void lockForPublication(CompiledChain chain) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Publication dependency locks require a transaction");
        try {
            var tenants = jdbc.queryForList("SELECT tenant_id FROM yc_chain_draft WHERE chain_code = ?", Long.class, chain.code());
            for (Long tenant : tenants) jdbc.queryForList("SELECT id FROM yc_tenant WHERE id = ? FOR SHARE NOWAIT", Long.class, tenant);
            var components = new TreeMap<String, SortedSet<String>>();
            var chains = new TreeSet<String>();
            chains.add(chain.code());
            var scripts = new TreeSet<String>();
            var operations = new TreeMap<String, SortedSet<String>>();
            var gateways = new TreeSet<String>();
            walk(chain.root(), node -> {
                if (node.childChain() != null) chains.add(node.childChain().code());
                if (node.componentInvocation() != null) {
                    var ref = node.componentInvocation();
                    components.computeIfAbsent(ref.code(), key -> new TreeSet<>()).add(ref.version());
                }
                if (node.scriptRef() != null) scripts.add(node.scriptRef().scriptCode());
                if ("dataOperation".equals(node.componentCode())) operations.computeIfAbsent(String.valueOf(node.config().get("operationCode")), key -> new TreeSet<>()).add(String.valueOf(node.config().get("operationVersion")));
                if ("actionTrigger".equals(node.componentCode())) gateways.add(String.valueOf(node.config().get("subjectCode")));
            });
            // Lock parent before versions; NOWAIT lets publication retry conflicting dependency edits.
            for (var entry : components.entrySet()) {
                jdbc.queryForList("SELECT id FROM yc_component WHERE component_code = ? FOR UPDATE NOWAIT", Long.class, entry.getKey());
                for (String version : entry.getValue()) jdbc.queryForList("SELECT v.component_id FROM yc_component_version v JOIN yc_component c ON c.id = v.component_id WHERE c.component_code = ? AND v.version_no = ? FOR UPDATE NOWAIT", Long.class, entry.getKey(), version);
            }
            for (String code : chains) jdbc.queryForList("SELECT id FROM yc_chain WHERE chain_name = ? FOR UPDATE NOWAIT", Long.class, code);
            for (String code : scripts) jdbc.queryForList("SELECT id FROM yc_script WHERE script_code = ? FOR UPDATE NOWAIT", Long.class, code);
            for (var entry : operations.entrySet()) {
                jdbc.queryForList("SELECT id FROM yc_data_operation WHERE operation_code = ? FOR UPDATE NOWAIT", Long.class, entry.getKey());
                for (String version : entry.getValue()) jdbc.queryForList("SELECT c.id FROM yc_connection c JOIN yc_data_operation_version v ON v.connection_id = c.id JOIN yc_data_operation o ON o.id = v.operation_id WHERE o.operation_code = ? AND v.version_no = ? FOR UPDATE NOWAIT", Long.class, entry.getKey(), version);
            }
            for (String code : gateways) jdbc.queryForList("SELECT id FROM yc_gateway_provider WHERE gateway_code = ? FOR UPDATE NOWAIT", Long.class, code);
        } catch (org.springframework.dao.DataAccessException failure) {
            if (com.yicore.engine.security.ResourceAccessService.isPublicationLockConflict(failure))
                throw new BizException(409, "发布依赖正在修改，请稍后重新发布");
            throw failure;
        }
    }
    /** A new draft has no root release manifest; its fixed component dependencies still do. */
    public void requireDraftDependencies(CompiledChain chain, long tenant) {
        requireDependencies(chain, false, tenant);
    }
    private void requireExecutable(CompiledChain chain, boolean storedRoot) {
        var roots = jdbc.queryForList("SELECT d.tenant_id FROM yc_chain_draft d JOIN yc_tenant t ON t.id = d.tenant_id AND t.enabled = 1 WHERE d.chain_code = ?", Long.class, chain.code());
        if (roots.size() != 1) throw new BizException(403, "流程租户不存在或已停用");
        long tenant = roots.getFirst();
        requireDependencies(chain, storedRoot, tenant);
    }
    public void requireComponentDependencies(CompiledChain chain, long tenant) {
        requireDependencies(chain, false, tenant);
    }
    private void requireDependencies(CompiledChain chain, boolean storedRoot, long tenant) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_tenant WHERE id = ? AND enabled = 1", Long.class, tenant) != 1)
            throw new BizException(403, "租户不存在或已停用");
        // Deduplicate within this admission only; the next request must recheck revocation and tenancy.
        Set<List<String>> tenantChecks = new HashSet<>();
        Set<String> gateways = new HashSet<>();
        Map<String, GatewayProtocol.Action[]> gatewayActions = new HashMap<>();
        Set<List<String>> operations = new HashSet<>();
        walk(chain.root(), node -> {
            if (node.childChain() != null) requireTenant(tenant, "yc_chain", "chain_name", node.childChain().code(), tenantChecks);
            if (node.componentInvocation() != null) requireTenant(tenant, "yc_component", "component_code", node.componentInvocation().code(), tenantChecks);
            if (node.scriptRef() != null) requireTenant(tenant, "yc_script", "script_code", node.scriptRef().scriptCode(), tenantChecks);
            if ("actionTrigger".equals(node.componentCode()) && gateways.add(String.valueOf(node.config().get("subjectCode"))) && jdbc.queryForObject(
                    "SELECT COUNT(*) FROM yc_gateway_provider WHERE gateway_code = ? AND tenant_id = ? AND enabled = 1",
                    Long.class, node.config().get("subjectCode"), tenant) != 1)
                throw new BizException(403, "网关不存在、已停用或属于其他租户，请调整依赖后重试");
            if ("actionTrigger".equals(node.componentCode())) {
                String code = String.valueOf(node.config().get("subjectCode"));
                var actions = gatewayActions.computeIfAbsent(code, key -> loadGatewayActions(key, tenant));
                String expected = actionContractHash(node);
                var action = Arrays.stream(actions).filter(a -> a.code().equals(node.config().get("actionCode"))).findFirst();
                if (action.isEmpty() || !expected.equals(GatewayActionContract.hash(action.get()))
                        || !Objects.equals(node.config().get("voidReturn"), action.get().voidReturn()))
                    throw new BizException(409, "网关动作契约已变化，请重新校验并发布");
            }
            if ("dataOperation".equals(node.componentCode())) {
                String code = String.valueOf(node.config().get("operationCode"));
                requireTenant(tenant, "yc_data_operation", "operation_code", code, tenantChecks);
                if (operations.add(List.of(code, String.valueOf(node.config().get("operationVersion"))))) {
                    Long mismatch = jdbc.queryForObject("SELECT COUNT(*) FROM yc_data_operation_version v JOIN yc_data_operation o ON o.id = v.operation_id JOIN yc_connection c ON c.id = v.connection_id WHERE o.operation_code = ? AND v.version_no = ? AND c.tenant_id <> ?", Long.class, code, node.config().get("operationVersion"), tenant);
                    if (mismatch != 0) throw new BizException(403, "数据操作连接的租户已变化，请重新配置");
                }
            }
        });
        var references = new LinkedHashMap<String, CompiledNode>();
        walk(chain.root(), node -> { if (node.componentInvocation() != null) { var c = node.componentInvocation(); references.put(c.code() + "@" + c.version(), node); } });
        for (var node : references.values()) {
            var ref = node.componentInvocation();
            if (jdbc.queryForObject("SELECT COUNT(*) FROM yc_component_version v JOIN yc_component c ON c.id = v.component_id WHERE c.component_code = ? AND v.version_no = ? AND c.enabled = 1 AND c.del_flag = '0' AND v.status IN ('PUBLISHED', 'RETIRED')", Long.class, ref.code(), Integer.parseInt(ref.version())) != 1)
                throw new BizException(409, "发布包包含已撤销或不可用的组件版本，请联系维护者");
        }
        Map<ScriptArtifactKey, PublishedScriptArtifact> scripts = new HashMap<>();
        if (storedRoot) requireManifest(chain, jdbc.queryForList("SELECT v.dependencies_json FROM yc_flow_version v JOIN yc_chain c ON c.id = v.chain_id WHERE c.chain_name = ? AND v.version_no = ?", String.class, chain.code(), Integer.parseInt(chain.version())), scripts);
        for (var node : references.values()) {
            var ref = node.componentInvocation();
            requireManifest(node.childChain(), jdbc.queryForList("SELECT v.dependencies_json FROM yc_component_version v JOIN yc_component c ON c.id = v.component_id WHERE c.component_code = ? AND v.version_no = ?", String.class, ref.code(), Integer.parseInt(ref.version())), scripts);
        }
    }
    private static String actionContractHash(CompiledNode node) {
        if (!(node.config().get("actionContractHash") instanceof String hash) || !hash.matches("[0-9a-f]{64}"))
            throw new BizException(409, "网关动作契约标识缺失或无效，请重新校验并发布");
        return hash;
    }
    private GatewayProtocol.Action[] loadGatewayActions(String code, long tenant) {
        var rows = jdbc.queryForList("SELECT actions_json FROM yc_gateway_provider WHERE gateway_code = ? AND tenant_id = ? AND enabled = 1", String.class, code, tenant);
        if (rows.size() != 1 || rows.getFirst() == null) throw new BizException(409, "网关动作定义不可用，请重新校验并发布");
        try {
            var actions = JSON.readValue(rows.getFirst(), GatewayProtocol.Action[].class);
            if (actions == null || Arrays.stream(actions).anyMatch(Objects::isNull)) throw new BizException(409, "网关动作定义无效");
            return actions;
        } catch (java.io.IOException invalid) { throw new BizException(409, "网关动作定义无效"); }
    }
    private void requireManifest(CompiledChain chain, List<String> rows, Map<ScriptArtifactKey, PublishedScriptArtifact> scripts) {
        if (rows.size() != 1 || rows.getFirst() == null) throw new BizException(409, "发布依赖清单缺失，请重新校验并发布");
        try {
            JsonNode manifest = JSON.readTree(rows.getFirst());
            if (manifest == null || !manifest.isArray() || manifest.isEmpty()) throw new BizException(409, "发布依赖清单无效");
            Set<JsonNode> expected = new HashSet<>();
            describe(chain, scripts).forEach(entry -> expected.add(JSON.valueToTree(entry)));
            if (manifest.size() != expected.size()) throw new BizException(409, "发布依赖清单不完整或与固定依赖不匹配，请重新校验并发布");
            for (var entry : manifest) if (!expected.remove(entry))
                throw new BizException(409, "发布依赖清单与固定依赖或当前运行能力构建不匹配，请重新校验并发布");
        } catch (java.io.IOException invalid) { throw new BizException(409, "发布依赖清单无效"); }
    }
    private void requireTenant(long tenant, String table, String column, String code, Set<List<String>> checked) {
        if (!checked.add(List.of(table, column, code))) return;
        if (jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ? AND tenant_id = ?", Long.class, code, tenant) != 1)
            throw new BizException(403, "发布包引用了其他租户的数据，请调整依赖归属并重新发布");
    }
    public static void walk(CompiledNode node, Consumer<CompiledNode> consumer) {
        walk(node, consumer, Collections.newSetFromMap(new IdentityHashMap<>()));
    }
    private static void walk(CompiledNode node, Consumer<CompiledNode> consumer, Set<CompiledNode> seen) {
        if (node == null || !seen.add(node)) return;
        consumer.accept(node);
        for (var child : node.children()) walk(child, consumer, seen);
        for (var child : node.cases().values()) walk(child, consumer, seen);
        for (var child : Arrays.asList(node.body(), node.condition(), node.thenBranch(), node.elseBranch(), node.catchBody(), node.finallyBody(), node.defaultCase())) walk(child, consumer, seen);
        if (node.childChain() != null) walk(node.childChain().root(), consumer, seen);
    }
    private static void transforms(Object value, Map<String, Map<String, String>> entries) {
        if (value instanceof Map<?, ?> map) {
            if (map.get("function") instanceof String code && map.get("version") instanceof Number version) add(entries, Map.of("kind", "TRANSFORM", "code", code, "version", version.toString(), "hash", fingerprint(com.yicore.engine.flow.FlowTransforms.class)));
            map.values().forEach(v -> transforms(v, entries));
        } else if (value instanceof List<?> values) values.forEach(v -> transforms(v, entries));
    }
    private static void add(Map<String, Map<String, String>> entries, Map<String, String> value) { entries.put(value.get("kind") + ":" + value.get("code") + "@" + value.get("version"), value); }
    private static void addArtifact(Map<String, Map<String, String>> entries, String code, Class<?> type) {
        add(entries, Map.of("kind", "ARTIFACT", "code", code, "version", "artifact-sha256", "hash", fingerprint(type)));
    }
    public static String fingerprint(Class<?> type) { return ArtifactFingerprint.of(type); }
}
