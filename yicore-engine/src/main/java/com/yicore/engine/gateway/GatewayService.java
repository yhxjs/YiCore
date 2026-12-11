/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.gateway;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.api.gateway.GatewayProtocol;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.TenantGuard;
import com.yicore.common.web.PageQuery;
import com.yicore.common.web.PageResult;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import static com.yicore.api.gateway.GatewayProtocol.*;

@Service
public class GatewayService {
    public enum RouteStrategy { ROUND_ROBIN, RANDOM, FIRST, LAST }
    public record ProviderForm(String code, String name, String description, boolean enabled, Integer revision) { }
    public record Instance(String instanceId, String endpoint, String ip, Instant registeredAt, Instant heartbeatAt, boolean online) { }
    public record ProviderView(long id, String code, String name, String description, String accessKey,
                               boolean enabled, List<Action> actions, List<Instance> instances, boolean instancesTruncated, int revision) { }
    public record Credential(long id, String accessKey, String secret) { }
    public record Provider(long id, long tenantId, String code, String name, String description, String accessKey,
                           String secretCiphertext, boolean enabled, List<Action> actions, long sequence, int revision) { }
    public record Target(Provider provider, Instance instance) { }
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final InteractionMasterKeyCipher cipher;
    private final SecureRandom random = new SecureRandom();
    private static final String SELECT = "SELECT p.* FROM yc_gateway_provider p JOIN yc_tenant t ON t.id = p.tenant_id AND t.enabled = 1 ";
    // Tenant execution leases also hold a shared lock; only the provider needs an exclusive lock.
    private static final String PROVIDER_LOCK = " FOR UPDATE OF p FOR SHARE OF t";
    private static final int INSTANCE_VIEW_LIMIT = 200;

    public GatewayService(JdbcTemplate jdbc, ObjectMapper json, InteractionMasterKeyCipher cipher) {
        this.jdbc = jdbc; this.json = json; this.cipher = cipher;
    }

    @Transactional(readOnly = true)
    public PageResult<ProviderView> list(int current, int size) {
        current = PageQuery.normalizeCurrent(current); size = PageQuery.normalizeSize(size);
        long tenant = TenantGuard.current();
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM yc_gateway_provider p JOIN yc_tenant t ON t.id = p.tenant_id AND t.enabled = 1 WHERE p.tenant_id = ?", Long.class, tenant);
        var page = providers("WHERE p.tenant_id = ? ORDER BY p.id LIMIT ? OFFSET ?", tenant, size, (long) (current - 1) * size);
        var instances = new HashMap<Long, List<Instance>>();
        if (!page.isEmpty()) {
            var ids = page.stream().map(Provider::id).toList();
            // Rank only this page's instances, retaining one extra row to signal truncation.
            String sql = "SELECT * FROM (SELECT i.*, expires_at > CURRENT_TIMESTAMP(3) AS online, ROW_NUMBER() OVER (PARTITION BY provider_id ORDER BY expires_at > CURRENT_TIMESTAMP(3) DESC, heartbeat_at DESC, instance_id) AS instance_rank FROM yc_gateway_instance i WHERE provider_id IN ("
                    + String.join(",", Collections.nCopies(ids.size(), "?")) + ")) ranked WHERE instance_rank <= " + (INSTANCE_VIEW_LIMIT + 1) + " ORDER BY provider_id, instance_rank";
            jdbc.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs -> instances.computeIfAbsent(rs.getLong("provider_id"), ignored -> new ArrayList<>()).add(instance(rs)), ids.toArray());
        }
        return PageResult.of(page.stream().map(p -> view(p, instances.getOrDefault(p.id(), List.of()))).toList(), total, current, size);
    }

    public ProviderView view(Provider p) {
        return view(p, instances(p.id(), " ORDER BY online DESC, heartbeat_at DESC, instance_id LIMIT " + (INSTANCE_VIEW_LIMIT + 1)));
    }

    private ProviderView view(Provider p, List<Instance> instances) {
        return new ProviderView(p.id(), p.code(), p.name(), p.description(), p.accessKey(),
                p.enabled(), p.actions(), instances.stream().limit(INSTANCE_VIEW_LIMIT).map(i -> new Instance(i.instanceId(), i.endpoint(), i.ip(),
                        i.registeredAt(), i.heartbeatAt(), p.enabled() && i.online())).toList(), instances.size() > INSTANCE_VIEW_LIMIT, p.revision());
    }

    @Transactional
    public Credential create(ProviderForm form) {
        validateForm(form);
        String key = "gw_" + randomToken(18), secret = randomToken(32);
        try {
            jdbc.update("INSERT INTO yc_gateway_provider(tenant_id, gateway_code, gateway_name, description, access_key, secret_ciphertext, enabled) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    TenantGuard.current(), form.code(), form.name().trim(), description(form), key,
                    cipher.encrypt(secret.getBytes(StandardCharsets.UTF_8)), form.enabled());
        } catch (DuplicateKeyException e) { throw new BizException(409, "网关标识已存在"); }
        long id = byKey(key).id(); audit(id, "gateway:create");
        return new Credential(id, key, secret);
    }

    @Transactional
    public void update(long id, ProviderForm form) {
        validateForm(form); Provider p = managed(id);
        if (!p.code().equals(form.code())) throw new BizException(400, "网关标识创建后不可修改");
        if (form.revision() == null || form.revision() < 1) throw new BizException(400, "请提供配置版本，刷新后重试");
        if (jdbc.update("UPDATE yc_gateway_provider SET gateway_name = ?, description = ?, enabled = ?, revision = revision + 1 WHERE id = ? AND revision = ?",
                form.name().trim(), description(form), form.enabled(), id, form.revision()) != 1)
            throw new BizException(409, "网关配置已被其他操作修改，请关闭后重新打开配置，核对接入状态再保存");
        if (!form.enabled()) jdbc.update("UPDATE yc_gateway_instance SET expires_at = CURRENT_TIMESTAMP(3) WHERE provider_id = ?", id);
        audit(id, "gateway:update");
    }

    @Transactional
    public Credential rotate(long id) {
        Provider p = managed(id); String secret = randomToken(32);
        jdbc.update("UPDATE yc_gateway_provider SET secret_ciphertext = ? WHERE id = ?", cipher.encrypt(secret.getBytes(StandardCharsets.UTF_8)), id);
        jdbc.update("UPDATE yc_gateway_instance SET expires_at = CURRENT_TIMESTAMP(3) WHERE provider_id = ?", id);
        audit(id, "gateway:rotate");
        return new Credential(id, p.accessKey(), secret);
    }

    private Provider managed(long id) {
        Provider p = providers("WHERE p.id = ?" + PROVIDER_LOCK, id).stream().findFirst().orElseThrow(() -> new BizException(404, "网关注册方不存在"));
        if (p.tenantId() != TenantGuard.current()) throw new BizException(403, "网关不属于当前租户");
        return p;
    }

    public Provider byKey(String key) {
        return providers("WHERE p.access_key = ?", key).stream().findFirst().orElseThrow(() -> new BizException(401, "网关鉴权失败"));
    }

    public Provider byCode(String code) {
        return providers("WHERE p.gateway_code = ?", code).stream().findFirst().orElse(null);
    }

    public List<Provider> catalog() { return providers("WHERE p.tenant_id = ? AND p.enabled = 1 AND p.actions_json IS NOT NULL ORDER BY p.id", TenantGuard.current()); }
    public String secret(Provider p) { return new String(cipher.decrypt(p.secretCiphertext()), StandardCharsets.UTF_8); }

    public void reserveNonce(String key, String nonce) {
        try { jdbc.update("INSERT INTO yc_gateway_nonce(access_key, nonce, expires_at) VALUES (?, ?, TIMESTAMPADD(SECOND, 600, CURRENT_TIMESTAMP))", key, nonce); }
        catch (DuplicateKeyException e) { throw new BizException(401, "请求已处理，请使用新的随机数"); }
    }

    @Scheduled(fixedDelay = 60_000)
    public void cleanupNonces() { jdbc.update("DELETE FROM yc_gateway_nonce WHERE expires_at < CURRENT_TIMESTAMP LIMIT 10000"); }

    /** Keep one day of offline diagnostics; delete bounded batches without blocking renewed leases. */
    @Scheduled(fixedDelay = 60_000)
    public void cleanupInstances() {
        jdbc.update("DELETE FROM yc_gateway_instance WHERE expires_at < TIMESTAMPADD(DAY, -1, CURRENT_TIMESTAMP(3)) ORDER BY expires_at LIMIT 1000");
    }

    @Transactional
    public Object registry(Provider authenticated, Request request, String ip) {
        Provider p = providers("WHERE p.id = ?" + PROVIDER_LOCK, authenticated.id()).stream().findFirst().orElseThrow(() -> new BizException(401, "网关鉴权失败"));
        if (!p.enabled() || !p.secretCiphertext().equals(authenticated.secretCiphertext()) || !p.code().equals(request.gatewayCode())) throw new BizException(403, "注册方未启用或网关不匹配");
        identifier(request.instanceId(), "实例标识");
        switch (request.method()) {
            case "REGISTER" -> {
                Registration registration;
                try { registration = json.convertValue(request.payload(), Registration.class); }
                catch (IllegalArgumentException e) { throw new BizException(400, "注册内容无效"); }
                if (registration == null) throw new BizException(400, "注册内容无效");
                validateEndpoint(registration.endpoint());
                List<Action> actions = validateActions(registration.actions());
                if (!p.actions().isEmpty() && !p.actions().equals(actions)
                        && jdbc.queryForObject("SELECT COUNT(*) FROM yc_gateway_instance WHERE provider_id = ? AND expires_at > CURRENT_TIMESTAMP(3)", Long.class, p.id()) > 0)
                    throw new BizException(409, "在线实例的动作定义不一致，请先下线旧实例");
                jdbc.update("UPDATE yc_gateway_provider SET actions_json = ? WHERE id = ?", write(actions), p.id());
                jdbc.update("UPDATE yc_gateway_instance SET expires_at = CURRENT_TIMESTAMP(3) WHERE provider_id = ? AND endpoint = ? AND instance_id <> ?", p.id(), registration.endpoint(), request.instanceId());
                jdbc.update("""
                        INSERT INTO yc_gateway_instance(provider_id, instance_id, endpoint, ip, expires_at)
                        VALUES (?, ?, ?, ?, TIMESTAMPADD(SECOND, 90, CURRENT_TIMESTAMP(3)))
                        ON DUPLICATE KEY UPDATE endpoint = VALUES(endpoint), ip = VALUES(ip),
                            heartbeat_at = CURRENT_TIMESTAMP(3), expires_at = TIMESTAMPADD(SECOND, 90, CURRENT_TIMESTAMP(3))
                        """, p.id(), request.instanceId(), registration.endpoint(), ip);
            }
            case "HEARTBEAT" -> {
                int changed = jdbc.update("UPDATE yc_gateway_instance SET heartbeat_at = CURRENT_TIMESTAMP(3), expires_at = TIMESTAMPADD(SECOND, 90, CURRENT_TIMESTAMP(3)) WHERE provider_id = ? AND instance_id = ? AND expires_at > CURRENT_TIMESTAMP(3)", p.id(), request.instanceId());
                if (changed != 1) throw new BizException(409, "实例已离线，请重新注册");
            }
            case "UNREGISTER" -> jdbc.update("UPDATE yc_gateway_instance SET expires_at = CURRENT_TIMESTAMP(3) WHERE provider_id = ? AND instance_id = ?", p.id(), request.instanceId());
            default -> throw new BizException(400, "不支持的注册方法");
        }
        return Map.of("heartbeatSeconds", HEARTBEAT_SECONDS, "leaseSeconds", LEASE_SECONDS);
    }

    @Transactional
    public Target select(String code, RouteStrategy strategy) {
        Provider p = providers("WHERE p.gateway_code = ? AND p.enabled = 1" + PROVIDER_LOCK, code).stream().findFirst().orElseThrow(() -> new BizException(503, "网关不可用"));
        var online = instances(p.id(), " AND expires_at > CURRENT_TIMESTAMP(3) ORDER BY instance_id");
        if (online.isEmpty()) throw new BizException(503, "网关没有在线实例");
        int index = switch (strategy) {
            case FIRST -> 0;
            case LAST -> online.size() - 1;
            case RANDOM -> ThreadLocalRandom.current().nextInt(online.size());
            case ROUND_ROBIN -> (int) Math.floorMod(p.sequence(), online.size());
        };
        if (strategy == RouteStrategy.ROUND_ROBIN) jdbc.update("UPDATE yc_gateway_provider SET route_sequence = ? WHERE id = ?", p.sequence() == Long.MAX_VALUE ? 0 : p.sequence() + 1, p.id());
        return new Target(p, online.get(index));
    }

    private List<Instance> instances(long id, String suffix) {
        return jdbc.query("SELECT *, expires_at > CURRENT_TIMESTAMP(3) AS online FROM yc_gateway_instance WHERE provider_id = ?" + suffix, (rs, row) -> instance(rs), id);
    }

    private Instance instance(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Instance(rs.getString("instance_id"), rs.getString("endpoint"), rs.getString("ip"), rs.getTimestamp("registered_at").toInstant(), rs.getTimestamp("heartbeat_at").toInstant(), rs.getBoolean("online"));
    }

    private List<Provider> providers(String where, Object... args) {
        return jdbc.query(SELECT + where, (rs, row) -> new Provider(rs.getLong("id"), rs.getLong("tenant_id"), rs.getString("gateway_code"), rs.getString("gateway_name"),
                rs.getString("description"), rs.getString("access_key"), rs.getString("secret_ciphertext"),
                rs.getBoolean("enabled"), rs.getString("actions_json") == null ? List.of() : read(rs.getString("actions_json"), new TypeReference<List<Action>>() { }), rs.getLong("route_sequence"), rs.getInt("revision")), args);
    }

    private void validateForm(ProviderForm form) {
        if (form == null) throw new BizException(400, "请填写注册方配置");
        identifier(form.code(), "网关标识");
        if (form.name() == null || form.name().isBlank() || form.name().length() > 128 || description(form).length() > 512) throw new BizException(400, "网关名称或说明无效");
    }

    private static void validateEndpoint(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            if (endpoint.length() > 1024 || !Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException();
        } catch (RuntimeException e) { throw new BizException(400, "实例地址需为完整 HTTP RPC 地址，不能包含凭证、查询参数或片段"); }
    }

    static List<Action> validateActions(List<Action> actions) {
        if (actions == null || actions.isEmpty() || actions.size() > 200) throw new BizException(400, "请注册 1 至 200 个动作");
        Set<String> codes = new HashSet<>();
        for (Action action : actions) {
            if (action == null) throw new BizException(400, "动作定义无效");
            identifier(action.code(), "动作标识");
            if (!codes.add(action.code()) || action.name() == null || action.name().isBlank() || action.name().length() > 128 || action.params() == null || action.params().size() > 100) throw new BizException(400, "动作定义无效或标识重复");
            Set<String> names = new HashSet<>();
            for (Param param : action.params()) {
                if (param == null) throw new BizException(400, "动作参数无效");
                identifier(param.name(), "参数名称");
                if (!names.add(param.name()) || param.type() == null || !Set.of("string", "number", "boolean", "json").contains(param.type())
                        || param.enumOptions() == null || param.enumOptions().size() > 100
                        || param.enumOptions().stream().anyMatch(Objects::isNull)) throw new BizException(400, "动作参数定义无效");
            }
        }
        return actions.stream().sorted(Comparator.comparing(Action::code)).toList();
    }

    private static void identifier(String value, String label) {
        if (value == null || !value.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")) throw new BizException(400, label + "需为 1 至 64 位字母、数字、下划线、点或短横线");
    }
    private static String description(ProviderForm f) { return f.description() == null ? "" : f.description().trim(); }
    private String randomToken(int bytes) { byte[] value = new byte[bytes]; random.nextBytes(value); return Base64.getUrlEncoder().withoutPadding().encodeToString(value); }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException("网关数据序列化失败", e); } }
    private <T> T read(String value, TypeReference<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw new IllegalStateException("网关数据读取失败", e); } }
    private void audit(long id, String action) {
        jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, 'GATEWAY', ?, '{}', ?)",
                com.yicore.common.security.SecurityContext.currentUserId(), com.yicore.common.security.SecurityContext.currentUsername(), action, Long.toString(id), TenantGuard.current());
    }
}
