/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yicore.common.security.SecurityContext;
import com.yicore.common.web.PageQuery;
import com.yicore.common.web.PageResult;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.callback.InteractionCallbackTargetPolicy;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.mapper.YcInteractionConsumerMapper;
import com.yicore.engine.util.LikeKeywordEscapeUtil;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class InteractionConsumerService {
    private com.yicore.engine.security.ResourceAccessService access;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAccess(com.yicore.engine.security.ResourceAccessService access) { this.access = access; }
    private com.yicore.engine.security.ExecutionAdmission admission;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAdmission(com.yicore.engine.security.ExecutionAdmission admission) { this.admission = admission; }

    private static final String ACTIVE = "0";
    private static final String DELETED = "2";
    private static final String CODE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{1,63}";

    private final YcInteractionConsumerMapper mapper;
    private final InteractionOwnKeyService ownKeyService;
    private final InteractionCryptoService crypto;
    private final InteractionCallbackTargetPolicy callbackTargetPolicy;

    public InteractionConsumerService(
            YcInteractionConsumerMapper mapper,
            InteractionOwnKeyService ownKeyService,
            InteractionCryptoService crypto,
            InteractionCallbackTargetPolicy callbackTargetPolicy) {
        this.mapper = mapper;
        this.ownKeyService = ownKeyService;
        this.crypto = crypto;
        this.callbackTargetPolicy = callbackTargetPolicy;
    }

    public PageResult<InteractionConsumerView> list(InteractionConsumerQuery query) {
        InteractionConsumerQuery actual = query != null ? query : new InteractionConsumerQuery();
        int current = PageQuery.normalizeCurrent(actual.getCurrent());
        int size = PageQuery.normalizeSize(actual.getSize());
        LambdaQueryWrapper<YcInteractionConsumer> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(YcInteractionConsumer::getDelFlag, ACTIVE)
                .like(StringUtils.isNotBlank(actual.getConsumerCode()),
                        YcInteractionConsumer::getConsumerCode,
                        LikeKeywordEscapeUtil.escape(actual.getConsumerCode()))
                .like(StringUtils.isNotBlank(actual.getConsumerName()),
                        YcInteractionConsumer::getConsumerName,
                        LikeKeywordEscapeUtil.escape(actual.getConsumerName()))
                .eq(actual.getCryptoSuite() != null,
                        YcInteractionConsumer::getCryptoSuite,
                        actual.getCryptoSuite() != null ? actual.getCryptoSuite().name() : null)
                .eq(actual.getEnable() != null, YcInteractionConsumer::getEnable, actual.getEnable())
                .orderByDesc(YcInteractionConsumer::getUpdateTime);
        access.scope(wrapper, com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, "interaction:read");
        Page<YcInteractionConsumer> page = mapper.selectPage(new Page<>(current, size), wrapper);
        List<YcInteractionConsumer> records = page.getRecords();
        Map<String, InteractionCryptoSuite> consumerSuites = new LinkedHashMap<>();
        for (YcInteractionConsumer consumer : records) {
            if (StringUtils.isNotBlank(consumer.getConsumerCode())
                    && StringUtils.isNotBlank(consumer.getCryptoSuite())) {
                consumerSuites.put(
                        consumer.getConsumerCode(),
                        InteractionCryptoSuite.of(consumer.getCryptoSuite()));
            }
        }
        Map<String, String> keySources = ownKeyService.keySources(consumerSuites);
        List<InteractionConsumerView> views = records.stream()
                .map(consumer -> toView(consumer, keySources.get(consumer.getConsumerCode())))
                .toList();
        return PageResult.of(views, page.getTotal(), (int) page.getCurrent(), (int) page.getSize());
    }

    public InteractionConsumerView get(Long id) {
        return toView(requireExists(id));
    }

    public YcInteractionConsumer requireEnabled(String consumerCode) {
        YcInteractionConsumer consumer = mapper.selectOne(new LambdaQueryWrapper<YcInteractionConsumer>()
                .eq(YcInteractionConsumer::getConsumerCode, consumerCode)
                .eq(YcInteractionConsumer::getDelFlag, ACTIVE)
                .eq(YcInteractionConsumer::getEnable, 1)
                .apply("EXISTS (SELECT 1 FROM yc_tenant t WHERE t.id = yc_interaction_consumer.tenant_id AND t.enabled = 1)")
                .last("LIMIT 1"));
        if (consumer == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND,
                    "使用方不存在或未启用");
        }
        return consumer;
    }

    @Transactional(rollbackFor = Exception.class)
    public InteractionConsumerView create(InteractionConsumerRequest request) {
        ValidatedConsumer validated = validate(request);
        ensureCodeAvailable(validated.consumerCode());
        Date now = new Date();
        String username = SecurityContext.currentUsernameOrSystem();
        YcInteractionConsumer consumer = new YcInteractionConsumer();
        consumer.setId(IdUtil.getSnowflakeNextId());
        consumer.setRevision(0);
        apply(consumer, request, validated);
        consumer.setCreateBy(username);
        consumer.setCreateTime(now);
        consumer.setUpdateBy(username);
        consumer.setUpdateTime(now);
        consumer.setDelFlag(ACTIVE);
        mapper.insert(consumer);
        access.recordOwner(com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, consumer.getId());
        admission.saveConsumerFlows(consumer.getId(), request.getAllowedChainCodes());
        return toView(consumer);
    }

    @Transactional(rollbackFor = Exception.class)
    public InteractionConsumerView update(Long id, InteractionConsumerRequest request) {
        access.require(com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, id, "interaction:manage");
        YcInteractionConsumer existing = requireExists(id);
        ValidatedConsumer validated = validate(request);
        if (!existing.getConsumerCode().equals(validated.consumerCode())) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "consumerCode 创建后不可修改");
        }
        requireRevision(request.getRevision(), existing);
        boolean suiteChanged = !existing.getCryptoSuite().equals(request.getCryptoSuite().name());
        apply(existing, request, validated);
        existing.setUpdateBy(SecurityContext.currentUsernameOrSystem());
        existing.setUpdateTime(new Date());
        existing.setRevision(request.getRevision() + 1);
        if (mapper.update(existing, new LambdaUpdateWrapper<YcInteractionConsumer>()
                .eq(YcInteractionConsumer::getId, id)
                .eq(YcInteractionConsumer::getDelFlag, ACTIVE)
                .eq(YcInteractionConsumer::getRevision, request.getRevision())) <= 0) {
            throw conflict();
        }
        if (suiteChanged) {
            ownKeyService.deleteConsumerKeys(existing.getConsumerCode());
        }
        admission.saveConsumerFlows(id, request.getAllowedChainCodes());
        return toView(existing);
    }

    @Transactional(rollbackFor = Exception.class)
    public void setEnabled(Long id, int enable, Integer revision) {
        if (enable != 0 && enable != 1) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "enable 只能为 0 或 1");
        }
        access.require(com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, id, "interaction:manage");
        YcInteractionConsumer existing = requireExists(id);
        requireRevision(revision, existing);
        LambdaUpdateWrapper<YcInteractionConsumer> update = new LambdaUpdateWrapper<>();
        update.eq(YcInteractionConsumer::getId, id)
                .eq(YcInteractionConsumer::getDelFlag, ACTIVE)
                .eq(YcInteractionConsumer::getRevision, revision)
                .set(YcInteractionConsumer::getRevision, revision + 1)
                .set(YcInteractionConsumer::getEnable, enable)
                .set(YcInteractionConsumer::getUpdateBy, SecurityContext.currentUsernameOrSystem())
                .set(YcInteractionConsumer::getUpdateTime, new Date());
        if (mapper.update(null, update) <= 0) {
            throw conflict();
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        access.require(com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, id, "interaction:manage");
        YcInteractionConsumer consumer = mapper.lockActiveById(id);
        if (consumer == null) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "使用方不存在或已删除");
        }
        LambdaUpdateWrapper<YcInteractionConsumer> update = new LambdaUpdateWrapper<>();
        update.eq(YcInteractionConsumer::getId, id)
                .eq(YcInteractionConsumer::getDelFlag, ACTIVE)
                .set(YcInteractionConsumer::getEnable, 0)
                .set(YcInteractionConsumer::getDelFlag, DELETED)
                .setSql("revision = revision + 1")
                .set(YcInteractionConsumer::getUpdateBy, SecurityContext.currentUsernameOrSystem())
                .set(YcInteractionConsumer::getUpdateTime, new Date());
        if (mapper.update(null, update) <= 0) {
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED, "使用方删除失败");
        }
        ownKeyService.deleteConsumerKeys(consumer.getConsumerCode());
    }

    private void ensureCodeAvailable(String consumerCode) {
        Long count = mapper.selectCount(new LambdaQueryWrapper<YcInteractionConsumer>()
                .eq(YcInteractionConsumer::getConsumerCode, consumerCode));
        if (count != null && count > 0) {
            throw new EnginePlatformException(
                    EngineErrorCode.CONCURRENT_MODIFICATION,
                    "consumerCode 已存在且不可复用");
        }
    }

    private ValidatedConsumer validate(InteractionConsumerRequest request) {
        if (request == null || StringUtils.isBlank(request.getConsumerCode())
                || !request.getConsumerCode().trim().matches(CODE_PATTERN)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "consumerCode 格式非法");
        }
        if (StringUtils.isBlank(request.getConsumerName()) || request.getCryptoSuite() == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "consumerName 和 cryptoSuite 不能为空");
        }
        if (request.getEnable() != null && request.getEnable() != 0 && request.getEnable() != 1) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "enable 只能为 0 或 1");
        }
        String origin = callbackTargetPolicy.validateAndNormalizeOrigin(
                request.getCallbackOrigin());
        byte[] publicKey = InteractionPemCodec.decode(request.getConsumerPublicKey());
        crypto.validatePublicKey(request.getCryptoSuite(), publicKey);
        return new ValidatedConsumer(request.getConsumerCode().trim(), origin, publicKey);
    }

    private static void apply(
            YcInteractionConsumer consumer,
            InteractionConsumerRequest request,
            ValidatedConsumer validated) {
        consumer.setConsumerCode(validated.consumerCode());
        consumer.setConsumerName(request.getConsumerName().trim());
        consumer.setCryptoSuite(request.getCryptoSuite().name());
        consumer.setCallbackOrigin(validated.origin());
        consumer.setEnvironmentCode(request.getEnvironmentCode());
        consumer.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(validated.publicKey()));
        consumer.setConsumerKeyFingerprint(InteractionPemCodec.fingerprint(validated.publicKey()));
        consumer.setEnable(request.getEnable() != null ? request.getEnable() : 1);
    }

    private InteractionConsumerView toView(YcInteractionConsumer consumer) {
        return toView(consumer, null);
    }

    private InteractionConsumerView toView(YcInteractionConsumer consumer, String precomputedKeySource) {
        InteractionCryptoSuite suite = InteractionCryptoSuite.of(consumer.getCryptoSuite());
        InteractionConsumerView view = new InteractionConsumerView();
        view.setId(consumer.getId());
        view.setRevision(consumer.getRevision());
        view.setConsumerCode(consumer.getConsumerCode());
        view.setConsumerName(consumer.getConsumerName());
        view.setCryptoSuite(suite);
        view.setCallbackOrigin(consumer.getCallbackOrigin());
        view.setEnvironmentCode(consumer.getEnvironmentCode());
        view.setConsumerPublicKey(consumer.getConsumerPublicKey());
        view.setConsumerKeyFingerprint(consumer.getConsumerKeyFingerprint());
        view.setEnable(consumer.getEnable());
        view.setAllowedChainCodes(admission.consumerFlows(consumer.getId()));
        view.setCreateTime(consumer.getCreateTime());
        view.setUpdateTime(consumer.getUpdateTime());
        view.setOwnKeySource(precomputedKeySource != null
                ? precomputedKeySource
                : ownKeyService.keySource(consumer.getConsumerCode(), suite));
        return view;
    }

    private YcInteractionConsumer requireExists(Long id) {
        access.require(com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, id, "interaction:read");
        YcInteractionConsumer consumer = id != null ? mapper.selectById(id) : null;
        if (consumer == null || DELETED.equals(consumer.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "使用方不存在");
        }
        return consumer;
    }

    private static void requireRevision(Integer revision, YcInteractionConsumer existing) {
        if (revision == null || revision < 0) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "revision 不能为空且必须非负");
        }
        if (!revision.equals(existing.getRevision())) {
            throw conflict();
        }
    }

    private static EnginePlatformException conflict() {
        return new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                "使用方已被修改或删除，请刷新后重试");
    }

    private record ValidatedConsumer(String consumerCode, String origin, byte[] publicKey) {
        private ValidatedConsumer {
            publicKey = publicKey.clone();
        }

        @Override
        public byte[] publicKey() {
            return publicKey.clone();
        }
    }
}
