/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistryResourceType;
import com.yicore.engine.cluster.RegistrySyncAction;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import com.yicore.engine.version.ChainPublishStatus;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable script source version writer and VALIDATE/publish gate. */
@Service
public class ScriptVersionServiceImpl implements ScriptVersionService {
    private static final String DEL_NORMAL = "0";
    private static final String DEL_DELETED = "2";
    private static final String STATUS_DRAFT_ONLY = "DRAFT_ONLY";
    private static final String STATUS_DIRTY = "DIRTY";
    private static final Set<String> LANGUAGES = Set.of("groovy", "js");

    private final YcScriptMapper scriptMapper;
    private final YcScriptVersionMapper versionMapper;
    private final ScriptValidationPort validationPort;
    private final ObjectMapper objectMapper;
    private final RegistryClusterSyncPublisherPort registryPublisher;

    public ScriptVersionServiceImpl(YcScriptMapper scriptMapper,
                                    YcScriptVersionMapper versionMapper,
                                    ScriptValidationPort validationPort,
                                    ObjectMapper objectMapper,
                                    RegistryClusterSyncPublisherPort registryPublisher) {
        this.scriptMapper = Objects.requireNonNull(scriptMapper, "scriptMapper");
        this.versionMapper = Objects.requireNonNull(versionMapper, "versionMapper");
        this.validationPort = Objects.requireNonNull(validationPort, "validationPort");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.registryPublisher = Objects.requireNonNull(registryPublisher, "registryPublisher");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public YcScriptVersion create(String scriptCode, String scriptName, String language,
                                  String source, String actor) {
        String code = required(scriptCode, "scriptCode");
        String normalizedLanguage = normalizeLanguage(language);
        String body = required(source, "source");
        if (scriptMapper.selectOne(new LambdaQueryWrapper<YcScript>()
                .eq(YcScript::getScriptCode, code).last("LIMIT 1")) != null) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED, "scriptCode 已存在: " + code);
        }
        long scriptId = IdUtil.getSnowflakeNextId();
        String hash = sha256(body);
        Date now = new Date();

        YcScriptVersion version = version(scriptId, 1, "CREATE", normalizedLanguage,
                body, hash, normalizeActor(actor), now);
        requireAffected(versionMapper.insert(version), EngineErrorCode.PERSISTENCE_FAILED, "无法创建脚本版本");

        YcScript script = new YcScript();
        script.setId(scriptId);
        script.setScriptCode(code);
        script.setScriptName(StringUtils.defaultIfBlank(scriptName, code));
        script.setLanguage(normalizedLanguage);
        script.setScriptData(body);
        script.setSourceHash(hash);
        script.setDraftVersionNo(1);
        script.setPublishedVersionNo(null);
        script.setPublishStatus(STATUS_DRAFT_ONLY);
        script.setRegistryRevision(0L);
        script.setEnable(1);
        script.setVersion(1);
        script.setDelFlag(DEL_NORMAL);
        script.setCreateBy(normalizeActor(actor));
        script.setCreateTime(now);
        script.setUpdateBy(script.getCreateBy());
        script.setUpdateTime(now);
        requireAffected(scriptMapper.insert(script), EngineErrorCode.PERSISTENCE_FAILED, "无法创建脚本");
        return version;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public YcScriptVersion save(long scriptId, int optimisticVersion, String source, String actor) {
        YcScript script = requireLocked(scriptId);
        if (!Objects.equals(script.getVersion(), optimisticVersion)) {
            throw new EnginePlatformException(
                    EngineErrorCode.CONCURRENT_MODIFICATION, "脚本版本冲突，请刷新后重试");
        }
        String body = required(source, "source");
        int next = script.getDraftVersionNo() + 1;
        String hash = sha256(body);
        String operator = normalizeActor(actor);
        Date now = new Date();
        YcScriptVersion version = version(scriptId, next, "SAVE_DRAFT", script.getLanguage(),
                body, hash, operator, now);
        requireAffected(versionMapper.insert(version), EngineErrorCode.PERSISTENCE_FAILED, "无法保存脚本版本");

        YcScript patch = new YcScript();
        patch.setId(scriptId);
        patch.setScriptData(body);
        patch.setSourceHash(hash);
        patch.setDraftVersionNo(next);
        patch.setVersion(optimisticVersion + 1);
        patch.setPublishStatus(script.getPublishedVersionNo() == null ? STATUS_DRAFT_ONLY : STATUS_DIRTY);
        patch.setUpdateBy(operator);
        patch.setUpdateTime(now);
        requireAffected(scriptMapper.updateById(patch), EngineErrorCode.PERSISTENCE_FAILED, "无法更新脚本草稿");
        return version;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ScriptValidationReceipt validate(long scriptId, int versionNo,
                                           String sourceHash, String actor) {
        if (versionNo <= 0 || StringUtils.isBlank(sourceHash)) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "versionNo 和 sourceHash 必须完整");
        }
        String operator = normalizeActor(actor);
        YcScript script = require(scriptId);
        assertCurrentDraft(script, versionNo, sourceHash);
        if (Objects.equals(script.getPublishedVersionNo(), versionNo)) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED, "已发布版本不可写入校验凭据");
        }
        YcScriptVersion version = versionMapper.selectExact(scriptId, versionNo);
        if (version == null || !sourceHash.equals(version.getSourceHash())) {
            throw new EnginePlatformException(
                    EngineErrorCode.CONCURRENT_MODIFICATION, "脚本版本或 hash 已变化");
        }
        ScriptValidationOutcome outcome = validationPort.validate(
                script.getScriptCode(), Integer.toString(versionNo), version.getLanguage(), version.getSource());
        ScriptValidationOutcome safeOutcome = outcome == null
                ? ScriptValidationOutcome.failure("VALIDATE_UNAVAILABLE", "校验端口未返回结果") : outcome;
        Instant validatedAt = Instant.now();
        ScriptValidationReceipt receipt = new ScriptValidationReceipt(versionNo, sourceHash,
                safeOutcome.success(), safeOutcome.errorCode(), safeOutcome.message(), validatedAt);
        String report = reportJson(receipt);

        // Hold the main row lock across both CAS writes so publish cannot pass the
        // published-pointer check while this report is being persisted.
        YcScript current = requireLocked(scriptId);
        assertCurrentDraft(current, versionNo, sourceHash);
        if (Objects.equals(current.getPublishedVersionNo(), versionNo)) {
            throw new EnginePlatformException(
                    EngineErrorCode.CONCURRENT_MODIFICATION, "校验期间版本已发布，丢弃报告");
        }
        requireAffected(versionMapper.updateValidationReceipt(scriptId, versionNo, sourceHash,
                report, operator), EngineErrorCode.CONCURRENT_MODIFICATION, "校验报告写回时版本已变化");
        requireAffected(scriptMapper.updateValidationStatus(scriptId, versionNo, sourceHash,
                safeOutcome.success() ? "READY_TO_PUBLISH" : "VALIDATE_FAILED", operator),
                EngineErrorCode.CONCURRENT_MODIFICATION, "校验状态写回时草稿已变化");
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public YcScriptVersion publish(long scriptId, int versionNo, String sourceHash, String actor) {
        YcScript script = requireLocked(scriptId);
        assertCurrentDraft(script, versionNo, sourceHash);
        if (script.getPublishedVersionNo() != null && script.getPublishedVersionNo() == versionNo) {
            throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED, "版本已经发布");
        }
        YcScriptVersion version = versionMapper.selectExact(scriptId, versionNo);
        if (version == null || !sourceHash.equals(version.getSourceHash())
                || !isSuccessfulReport(version.getValidateReportJson(), versionNo, sourceHash)) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED, "脚本版本缺少匹配的成功校验凭据");
        }
        requireAffected(versionMapper.updatePublishAction(scriptId, versionNo, sourceHash),
                EngineErrorCode.CONCURRENT_MODIFICATION, "发布时脚本版本已变化");
        UpdateWrapper<YcScript> update = new UpdateWrapper<>();
        update.eq("id", scriptId)
                .eq("version", script.getVersion())
                .eq("draft_version_no", versionNo)
                .eq("source_hash", sourceHash)
                .set("published_version_no", versionNo)
                .set("publish_status", ChainPublishStatus.PUBLISHED)
                .set("registry_revision", script.getRegistryRevision() + 1L)
                .set("version", script.getVersion() + 1)
                .set("update_by", normalizeActor(actor))
                .set("update_time", new Date());
        requireAffected(scriptMapper.update(null, update),
                EngineErrorCode.CONCURRENT_MODIFICATION, "发布时脚本草稿已变化");
        registryPublisher.publishAfterCommit(new RegistrySyncEvent(
                RegistryResourceType.SCRIPT, RegistrySyncAction.PUBLISH,
                script.getScriptCode(), Integer.toString(versionNo), sourceHash,
                script.getRegistryRevision() + 1L,
                null, Instant.now()));
        return version;
    }

    private YcScript requireLocked(long scriptId) {
        YcScript script = scriptMapper.selectByIdForUpdate(scriptId);
        if (script == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND, "脚本不存在: " + scriptId);
        }
        if (DEL_DELETED.equals(script.getDelFlag())) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND, "脚本不存在: " + scriptId);
        }
        return script;
    }

    private YcScript require(long scriptId) {
        YcScript script = scriptMapper.selectById(scriptId);
        if (script == null || DEL_DELETED.equals(script.getDelFlag())) {
            throw new EnginePlatformException(
                    EngineErrorCode.RESOURCE_NOT_FOUND, "脚本不存在: " + scriptId);
        }
        return script;
    }

    private static void assertCurrentDraft(YcScript script, int versionNo, String sourceHash) {
        if (!Objects.equals(script.getDraftVersionNo(), versionNo)
                || !Objects.equals(script.getSourceHash(), sourceHash)) {
            throw new EnginePlatformException(
                    EngineErrorCode.CONCURRENT_MODIFICATION, "脚本草稿版本或 hash 已过期");
        }
    }

    private String reportJson(ScriptValidationReceipt receipt) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "versionNo", receipt.versionNo(),
                    "sourceHash", receipt.sourceHash(),
                    "success", receipt.success(),
                    "errorCode", Objects.toString(receipt.errorCode(), ""),
                    "message", Objects.toString(receipt.message(), ""),
                    "validatedAt", receipt.validatedAt().toString()));
        } catch (Exception exception) {
            throw new EnginePlatformException(
                    EngineErrorCode.PERSISTENCE_FAILED, "校验报告序列化失败", exception);
        }
    }

    private boolean isSuccessfulReport(String report, int versionNo, String sourceHash) {
        if (StringUtils.isBlank(report)) {
            return false;
        }
        try {
            JsonNode node = objectMapper.readTree(report);
            return node.path("success").asBoolean(false)
                    && versionNo == node.path("versionNo").asInt(-1)
                    && sourceHash.equals(node.path("sourceHash").asText());
        } catch (Exception exception) {
            return false;
        }
    }

    private static YcScriptVersion version(long scriptId, int no, String action,
                                           String language, String source, String hash,
                                           String actor, Date now) {
        YcScriptVersion version = new YcScriptVersion();
        version.setId(IdUtil.getSnowflakeNextId());
        version.setScriptId(scriptId);
        version.setVersionNo(no);
        version.setAction(action);
        version.setLanguage(language);
        version.setSource(source);
        version.setSourceHash(hash);
        version.setCreateBy(actor);
        version.setCreateTime(now);
        return version;
    }

    private static String normalizeLanguage(String language) {
        String value = required(language, "language").toLowerCase(java.util.Locale.ROOT);
        if (!LANGUAGES.contains(value)) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "不支持的脚本语言: " + language);
        }
        return value;
    }

    private static String required(String value, String field) {
        if (StringUtils.isBlank(value)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, field + " 不能为空");
        }
        return value;
    }

    private static String normalizeActor(String actor) {
        return StringUtils.defaultIfBlank(actor, SecurityContext.currentUsernameOrSystem());
    }

    private static String sha256(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static void requireAffected(int rows, EngineErrorCode code, String message) {
        if (rows <= 0) {
            throw new EnginePlatformException(code, message);
        }
    }
}
