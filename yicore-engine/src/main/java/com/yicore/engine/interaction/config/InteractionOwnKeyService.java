/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionOwnKey;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.mapper.YcInteractionConsumerMapper;
import com.yicore.engine.interaction.mapper.YcInteractionOwnKeyMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class InteractionOwnKeyService {

    public static final String GLOBAL_SCOPE_REF = "GLOBAL";

    private final YcInteractionOwnKeyMapper mapper;
    private final YcInteractionConsumerMapper consumerMapper;
    private final InteractionCryptoService crypto;
    private final InteractionMasterKeyCipher masterKeyCipher;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public InteractionOwnKeyService(
            YcInteractionOwnKeyMapper mapper,
            YcInteractionConsumerMapper consumerMapper,
            InteractionCryptoService crypto,
            InteractionMasterKeyCipher masterKeyCipher,
            JdbcTemplate jdbc,
            ObjectMapper json) {
        this.mapper = mapper;
        this.consumerMapper = consumerMapper;
        this.crypto = crypto;
        this.masterKeyCipher = masterKeyCipher;
        this.jdbc = jdbc;
        this.json = json;
    }

    public ResolvedInteractionKey resolve(String consumerCode, InteractionCryptoSuite suite) {
        YcInteractionOwnKey stored = find(InteractionScopeType.CONSUMER, consumerCode, suite);
        if (stored == null) {
            stored = find(InteractionScopeType.GLOBAL, GLOBAL_SCOPE_REF, suite);
        }
        if (stored == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND,
                    "未配置可用的我方交互密钥");
        }
        return new ResolvedInteractionKey(
                InteractionScopeType.valueOf(stored.getScopeType()),
                stored.getScopeRef(),
                suite,
                InteractionPemCodec.decode(stored.getPublicKey()),
                masterKeyCipher.decrypt(stored.getPrivateKeyCiphertext()),
                stored.getKeyFingerprint());
    }

    public String keySource(String consumerCode, InteractionCryptoSuite suite) {
        if (find(InteractionScopeType.CONSUMER, consumerCode, suite) != null) {
            return InteractionScopeType.CONSUMER.name();
        }
        return find(InteractionScopeType.GLOBAL, GLOBAL_SCOPE_REF, suite) != null
                ? InteractionScopeType.GLOBAL.name() : "MISSING";
    }

    public Map<String, String> keySources(Map<String, InteractionCryptoSuite> consumerSuites) {
        if (consumerSuites == null || consumerSuites.isEmpty()) {
            return Collections.emptyMap();
        }
        List<YcInteractionOwnKey> globalKeys = mapper.selectList(new LambdaQueryWrapper<YcInteractionOwnKey>()
                .eq(YcInteractionOwnKey::getScopeType, InteractionScopeType.GLOBAL.name())
                .eq(YcInteractionOwnKey::getScopeRef, GLOBAL_SCOPE_REF));
        Set<String> globalSuites = new HashSet<>();
        if (globalKeys != null) {
            for (YcInteractionOwnKey k : globalKeys) {
                if (k.getCryptoSuite() != null) {
                    globalSuites.add(k.getCryptoSuite());
                }
            }
        }

        List<YcInteractionOwnKey> dedicatedKeys = mapper.selectList(new LambdaQueryWrapper<YcInteractionOwnKey>()
                .eq(YcInteractionOwnKey::getScopeType, InteractionScopeType.CONSUMER.name())
                .in(YcInteractionOwnKey::getScopeRef, consumerSuites.keySet()));
        Set<String> dedicatedMatches = new HashSet<>();
        if (dedicatedKeys != null) {
            for (YcInteractionOwnKey k : dedicatedKeys) {
                if (k.getScopeRef() != null && k.getCryptoSuite() != null) {
                    dedicatedMatches.add(k.getScopeRef() + ":" + k.getCryptoSuite());
                }
            }
        }

        Map<String, String> results = new HashMap<>(consumerSuites.size());
        for (Map.Entry<String, InteractionCryptoSuite> entry : consumerSuites.entrySet()) {
            String code = entry.getKey();
            InteractionCryptoSuite suite = entry.getValue();
            if (suite == null) {
                results.put(code, "MISSING");
                continue;
            }
            if (dedicatedMatches.contains(code + ":" + suite.name())) {
                results.put(code, InteractionScopeType.CONSUMER.name());
            } else if (globalSuites.contains(suite.name())) {
                results.put(code, InteractionScopeType.GLOBAL.name());
            } else {
                results.put(code, "MISSING");
            }
        }
        return results;
    }

    public List<InteractionKeyStatusView> globalStatuses() {
        return List.of(
                status(InteractionScopeType.GLOBAL, GLOBAL_SCOPE_REF, InteractionCryptoSuite.RSA_AES),
                status(InteractionScopeType.GLOBAL, GLOBAL_SCOPE_REF, InteractionCryptoSuite.SM2_SM4));
    }

    public InteractionKeyStatusView effectiveStatus(
            String consumerCode,
            InteractionCryptoSuite suite) {
        InteractionKeyStatusView consumerKey = status(
                InteractionScopeType.CONSUMER, consumerCode, suite);
        return consumerKey.isConfigured()
                ? consumerKey
                : status(InteractionScopeType.GLOBAL, GLOBAL_SCOPE_REF, suite);
    }

    public InteractionKeyStatusView status(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite) {
        String normalizedRef = normalizeScope(scopeType, scopeRef);
        YcInteractionOwnKey stored = find(scopeType, normalizedRef, suite);
        InteractionKeyStatusView view = new InteractionKeyStatusView();
        view.setScopeType(scopeType);
        view.setScopeRef(normalizedRef);
        view.setCryptoSuite(suite);
        view.setMasterKeyConfigured(masterKeyCipher.isConfigured());
        view.setConfigured(stored != null);
        if (stored != null) {
            view.setPublicKeyPem(stored.getPublicKey());
            view.setKeyFingerprint(stored.getKeyFingerprint());
            view.setKeyVersion(stored.getId().toString());
            view.setUpdateTime(stored.getUpdateTime());
        }
        return view;
    }

    @Transactional(rollbackFor = Exception.class)
    public InteractionGeneratedKeyView generate(InteractionKeyRequest request) {
        requireRequest(request);
        String scopeRef = lockScope(request.getScopeType(), request.getScopeRef());
        InteractionKeyPair pair = crypto.generateKeyPair(request.getCryptoSuite());
        Long version = persist(request.getScopeType(), scopeRef, request.getCryptoSuite(),
                pair.publicKey(), pair.privateKey(), request.getExpectedKeyVersion(), "interaction:key:generate");
        return generatedView(request.getScopeType(), scopeRef, request.getCryptoSuite(), pair, version);
    }

    @Transactional(rollbackFor = Exception.class)
    public InteractionGeneratedKeyView importKey(InteractionKeyRequest request) {
        requireRequest(request);
        if (StringUtils.isBlank(request.getPublicKeyPem())
                || StringUtils.isBlank(request.getPrivateKeyPem())) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "导入我方密钥必须同时提供公钥和私钥");
        }
        String scopeRef = lockScope(request.getScopeType(), request.getScopeRef());
        byte[] publicKey = InteractionPemCodec.decode(request.getPublicKeyPem());
        byte[] privateKey = InteractionPemCodec.decode(request.getPrivateKeyPem());
        crypto.validateKeyPair(request.getCryptoSuite(), publicKey, privateKey);
        Long version = persist(request.getScopeType(), scopeRef, request.getCryptoSuite(),
                publicKey, privateKey, request.getExpectedKeyVersion(), "interaction:key:import");
        return generatedView(
                request.getScopeType(), scopeRef, request.getCryptoSuite(),
                new InteractionKeyPair(publicKey, privateKey), version);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteConsumerKey(String consumerCode, InteractionCryptoSuite suite) {
        delete(InteractionScopeType.CONSUMER, consumerCode, suite);
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite) {
        delete(scopeType, scopeRef, suite, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite,
            String expectedKeyVersion) {
        if (scopeType == null || suite == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "scopeType 和 cryptoSuite 不能为空");
        }
        Long expectedId = parseVersion(expectedKeyVersion);
        if (expectedId == null) {
            throw conflict();
        }
        String normalizedRef = lockScope(scopeType, scopeRef);
        YcInteractionOwnKey previous = find(scopeType, normalizedRef, suite);
        if (previous == null || !Objects.equals(previous.getId(), expectedId)) throw conflict();
        int deleted = mapper.delete(new LambdaQueryWrapper<YcInteractionOwnKey>()
                .eq(YcInteractionOwnKey::getId, expectedId)
                .eq(YcInteractionOwnKey::getScopeType, scopeType.name())
                .eq(YcInteractionOwnKey::getScopeRef, normalizedRef)
                .eq(YcInteractionOwnKey::getCryptoSuite, suite.name()));
        if (deleted != 1) {
            throw conflict();
        }
        audit("interaction:key:delete", previous, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteConsumerKeys(String consumerCode) {
        // The caller holds the consumer lock, including while it is being soft-deleted.
        var previous = mapper.selectList(new LambdaQueryWrapper<YcInteractionOwnKey>()
                .eq(YcInteractionOwnKey::getScopeType, InteractionScopeType.CONSUMER.name())
                .eq(YcInteractionOwnKey::getScopeRef, consumerCode).last("FOR UPDATE"));
        int deleted = mapper.delete(new LambdaQueryWrapper<YcInteractionOwnKey>()
                .eq(YcInteractionOwnKey::getScopeType, InteractionScopeType.CONSUMER.name())
                .eq(YcInteractionOwnKey::getScopeRef, consumerCode));
        if (deleted != previous.size()) throw conflict();
        previous.forEach(key -> audit("interaction:key:delete", key, null));
    }

    private Long persist(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite,
            byte[] publicKey,
            byte[] privateKey,
            String expectedKeyVersion,
            String action) {
        crypto.validateKeyPair(suite, publicKey, privateKey);
        Long expectedId = parseVersion(expectedKeyVersion);
        YcInteractionOwnKey previous = find(scopeType, scopeRef, suite);
        if (expectedId == null && previous != null
                || expectedId != null && (previous == null || !Objects.equals(previous.getId(), expectedId))) {
            throw conflict();
        }
        Date now = new Date();
        String username = SecurityContext.currentUsernameOrSystem();
        YcInteractionOwnKey key = new YcInteractionOwnKey();
        key.setId(IdUtil.getSnowflakeNextId());
        key.setScopeType(scopeType.name());
        key.setScopeRef(scopeRef);
        key.setCryptoSuite(suite.name());
        key.setCreateBy(username);
        key.setCreateTime(now);
        key.setPublicKey(InteractionPemCodec.publicKeyPem(publicKey));
        key.setPrivateKeyCiphertext(masterKeyCipher.encrypt(privateKey));
        key.setKeyFingerprint(InteractionPemCodec.fingerprint(publicKey));
        key.setUpdateBy(username);
        key.setUpdateTime(now);
        try {
            int changed = expectedId == null ? mapper.insert(key) : mapper.replaceIfVersion(key, expectedId);
            if (changed != 1) {
                throw conflict();
            }
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
        audit(action, previous, key);
        return key.getId();
    }

    private void audit(String action, YcInteractionOwnKey previous, YcInteractionOwnKey current) {
        YcInteractionOwnKey scope = current == null ? previous : current;
        // Global keys belong to the platform tenant; consumer keys follow the resource, not the actor.
        Long tenantId = InteractionScopeType.GLOBAL.name().equals(scope.getScopeType()) ? 1L
                : jdbc.queryForObject("SELECT tenant_id FROM yc_interaction_consumer WHERE consumer_code = ?", Long.class, scope.getScopeRef());
        var details = new LinkedHashMap<String, Object>();
        details.put("scopeType", scope.getScopeType()); details.put("scopeRef", scope.getScopeRef());
        details.put("cryptoSuite", scope.getCryptoSuite());
        details.put("oldVersion", previous == null ? null : previous.getId().toString());
        details.put("oldFingerprint", previous == null ? null : previous.getKeyFingerprint());
        details.put("newVersion", current == null ? null : current.getId().toString());
        details.put("newFingerprint", current == null ? null : current.getKeyFingerprint());
        try {
            jdbc.update("INSERT INTO yc_audit_log(actor_id, actor_name, action_code, resource_type, resource_id, detail_json, tenant_id) VALUES (?, ?, ?, 'INTERACTION_KEY', ?, ?, ?)",
                    SecurityContext.currentUserId(), SecurityContext.currentUsernameOrSystem(), action,
                    scope.getScopeRef(), json.writeValueAsString(details), tenantId);
        } catch (java.io.IOException failure) { throw new IllegalStateException("交互密钥审计无法序列化", failure); }
    }

    private InteractionGeneratedKeyView generatedView(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite,
            InteractionKeyPair pair,
            Long version) {
        InteractionGeneratedKeyView view = new InteractionGeneratedKeyView();
        view.setScopeType(scopeType);
        view.setScopeRef(scopeRef);
        view.setCryptoSuite(suite);
        view.setPublicKeyPem(InteractionPemCodec.publicKeyPem(pair.publicKey()));
        view.setPrivateKeyPem(InteractionPemCodec.privateKeyPem(pair.privateKey()));
        view.setKeyFingerprint(InteractionPemCodec.fingerprint(pair.publicKey()));
        view.setKeyVersion(version.toString());
        return view;
    }

    private String lockScope(InteractionScopeType scopeType, String scopeRef) {
        String normalized = normalizeScope(scopeType, scopeRef);
        if (scopeType == InteractionScopeType.GLOBAL) {
            return normalized;
        }
        YcInteractionConsumer consumer = consumerMapper.lockActiveByCode(normalized);
        if (consumer == null) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "使用方不存在或已删除");
        }
        return consumer.getConsumerCode();
    }

    private static Long parseVersion(String value) {
        if (value == null) {
            return null;
        }
        try {
            if (!value.matches("[1-9][0-9]{0,18}")) {
                throw new NumberFormatException();
            }
            return Long.valueOf(value);
        } catch (NumberFormatException invalid) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "expectedKeyVersion 格式非法");
        }
    }

    private static EnginePlatformException conflict() {
        return new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                "密钥已变更，请刷新后确认当前密钥再重试");
    }

    private YcInteractionOwnKey find(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite) {
        if (scopeType == null || suite == null || StringUtils.isBlank(scopeRef)) {
            return null;
        }
        return mapper.selectOne(new LambdaQueryWrapper<YcInteractionOwnKey>()
                .eq(YcInteractionOwnKey::getScopeType, scopeType.name())
                .eq(YcInteractionOwnKey::getScopeRef, scopeRef)
                .eq(YcInteractionOwnKey::getCryptoSuite, suite.name())
                .last("LIMIT 1"));
    }

    private static void requireRequest(InteractionKeyRequest request) {
        if (request == null || request.getScopeType() == null || request.getCryptoSuite() == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "scopeType 和 cryptoSuite 不能为空");
        }
    }

    private static String normalizeScope(InteractionScopeType scopeType, String scopeRef) {
        if (scopeType == InteractionScopeType.GLOBAL) {
            return GLOBAL_SCOPE_REF;
        }
        String normalized = StringUtils.trimToNull(scopeRef);
        if (normalized == null || !normalized.matches("[A-Za-z0-9][A-Za-z0-9._-]{1,63}")) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "使用方专属密钥必须提供合法 scopeRef");
        }
        return normalized;
    }
}
