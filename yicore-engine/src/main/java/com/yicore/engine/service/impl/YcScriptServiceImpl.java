/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yicore.common.web.PageResult;
import com.yicore.common.web.PageQuery;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistryResourceType;
import com.yicore.engine.cluster.RegistrySyncAction;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.domain.dto.YcScriptDTO;
import com.yicore.engine.domain.dto.YcScriptQueryDTO;
import com.yicore.engine.domain.dto.YcScriptValidateDTO;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.domain.vo.YcScriptVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.service.YcScriptService;
import com.yicore.engine.util.LikeKeywordEscapeUtil;
import com.yicore.engine.script.ScriptValidationReceipt;
import com.yicore.engine.script.ScriptVersionService;
import com.yicore.engine.version.YcRefIndexService;
import com.yicore.engine.version.RetainedVersionReferenceService;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class YcScriptServiceImpl implements YcScriptService {

    private static final Logger log = LoggerFactory.getLogger(YcScriptServiceImpl.class);

    private static final String DEL_NORMAL = "0";
    private static final String DEL_DELETED = "2";
    private static final int ENABLE_ON = 1;
    private static final int ENABLE_OFF = 0;

    private static final Set<String> LANGUAGE_WHITELIST = Set.of("groovy", "js");

    private final YcScriptMapper ycScriptMapper;
    private final RegistryClusterSyncPublisherPort ruleClusterSyncPublisher;
    private final YcRefIndexService refIndexService;
    private final ScriptVersionService scriptVersionService;
    private final ResourceAccessService resourceAccess;
    private final RetainedVersionReferenceService retainedVersionReferenceService;

    @Override
    public PageResult<YcScriptVO> list(YcScriptQueryDTO queryDTO) {
        int current = PageQuery.normalizeCurrent(queryDTO.getCurrent());
        int size = PageQuery.normalizeSize(queryDTO.getSize());

        LambdaQueryWrapper<YcScript> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(YcScript::getDelFlag, DEL_NORMAL)
                .like(StringUtils.isNotBlank(queryDTO.getScriptCode()), YcScript::getScriptCode,
                        LikeKeywordEscapeUtil.escape(queryDTO.getScriptCode()))
                .like(StringUtils.isNotBlank(queryDTO.getScriptName()), YcScript::getScriptName,
                        LikeKeywordEscapeUtil.escape(queryDTO.getScriptName()))
                .eq(StringUtils.isNotBlank(queryDTO.getLanguage()), YcScript::getLanguage, queryDTO.getLanguage())
                .eq(queryDTO.getEnable() != null, YcScript::getEnable, queryDTO.getEnable())
                .orderByDesc(YcScript::getUpdateTime)
                .orderByDesc(YcScript::getCreateTime);

        resourceAccess.scope(wrapper, Type.SCRIPT, "script:read");
        Page<YcScript> page = ycScriptMapper.selectPage(new Page<>(current, size), wrapper);
        List<YcScriptVO> voList = BeanUtil.copyToList(page.getRecords(), YcScriptVO.class);
        var permissions = resourceAccess.permissions(Type.SCRIPT, voList.stream().map(YcScriptVO::getId).toList());
        voList.forEach(row -> row.setPermissions(permissions.getOrDefault(String.valueOf(row.getId()), java.util.Set.of())));
        return PageResult.of(voList, page.getTotal(), (int) page.getCurrent(), (int) page.getSize());
    }

    @Override
    public YcScriptVO getById(Long id) {
        resourceAccess.require(Type.SCRIPT, id, "script:read");
        YcScript script = requireExists(id);
        var view = BeanUtil.copyProperties(script, YcScriptVO.class);
        view.setPermissions(resourceAccess.permissions(Type.SCRIPT, java.util.List.of(id)).getOrDefault(String.valueOf(id), java.util.Set.of()));
        return view;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void update(YcScriptDTO dto) {
        if (dto == null || dto.getId() == null || dto.getVersion() == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "id 和 version 不能为空");
        }
        resourceAccess.require(Type.SCRIPT, dto.getId(), "script:edit");
        YcScript existing = requireExists(dto.getId());
        assertImmutableIdentity(existing, dto);
        if (StringUtils.isBlank(dto.getScriptData())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "scriptData 不能为空");
        }
        scriptVersionService.save(dto.getId(), dto.getVersion(), dto.getScriptData(),
                SecurityContext.currentUsernameOrSystem());
        updateMetadata(dto, existing);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public YcScriptVersion createVersion(YcScriptDTO dto) {
        resourceAccess.requireOperation("script:edit");
        resourceAccess.requireOperation("script:read");
        if (dto == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "脚本参数不能为空");
        }
        String scriptCode = dto.getScriptCode();
        if (StringUtils.isBlank(scriptCode)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "scriptCode 不能为空");
        }
        validateLanguage(dto.getLanguage());
        if (StringUtils.isBlank(dto.getScriptData())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "scriptData 不能为空");
        }
        YcScriptVersion version = scriptVersionService.create(
                scriptCode, dto.getScriptName(), normalizeLanguage(dto.getLanguage()),
                dto.getScriptData(), SecurityContext.currentUsernameOrSystem());
        YcScript patch = new YcScript();
        patch.setId(version.getScriptId());
        patch.setScriptName(StringUtils.defaultIfBlank(dto.getScriptName(), scriptCode));
        patch.setEnable(dto.getEnable() == null ? ENABLE_ON : dto.getEnable());
        patch.setUpdateBy(SecurityContext.currentUsernameOrSystem());
        patch.setUpdateTime(new Date());
        if (ycScriptMapper.updateById(patch) <= 0) {
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED, "脚本元数据写入失败");
        }
        resourceAccess.recordOwner(Type.SCRIPT, version.getScriptId());
        return version;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ScriptValidationReceipt validateVersion(Long id, YcScriptValidateDTO dto) {
        resourceAccess.require(Type.SCRIPT, id, "script:execute");
        if (id == null || dto == null || dto.getVersionNo() == null
                || StringUtils.isBlank(dto.getSourceHash())) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "id、versionNo 和 sourceHash 必须完整");
        }
        return scriptVersionService.validate(id, dto.getVersionNo(), dto.getSourceHash(),
                SecurityContext.currentUsernameOrSystem());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public YcScriptVersion publishVersion(Long id, YcScriptValidateDTO dto) {
        resourceAccess.require(Type.SCRIPT, id, "script:publish");
        resourceAccess.require(Type.SCRIPT, id, "script:read");
        if (id == null || dto == null || dto.getVersionNo() == null
                || StringUtils.isBlank(dto.getSourceHash())) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "id、versionNo 和 sourceHash 必须完整");
        }
        return scriptVersionService.publish(id, dto.getVersionNo(), dto.getSourceHash(),
                SecurityContext.currentUsernameOrSystem());
    }

    private void updateMetadata(YcScriptDTO dto, YcScript existing) {
        YcScript patch = new YcScript();
        patch.setId(existing.getId());
        patch.setScriptName(StringUtils.defaultIfBlank(dto.getScriptName(), existing.getScriptName()));
        patch.setUpdateBy(SecurityContext.currentUsernameOrSystem());
        patch.setUpdateTime(new Date());
        if (ycScriptMapper.updateById(patch) <= 0) {
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED, "脚本元数据更新失败");
        }
    }

    private static void assertImmutableIdentity(YcScript existing, YcScriptDTO dto) {
        String requestedCode = dto.getScriptCode();
        if (StringUtils.isNotBlank(requestedCode) && !requestedCode.equals(existing.getScriptCode())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "scriptCode 创建后不可修改");
        }
        if (StringUtils.isNotBlank(dto.getLanguage())
                && !normalizeLanguage(dto.getLanguage()).equals(existing.getLanguage())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "language 创建后不可修改");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void enable(Long id, Integer enable) {
        resourceAccess.require(Type.SCRIPT, id, "script:publish");
        if (enable == null || (enable != ENABLE_ON && enable != ENABLE_OFF)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "enable 只能为 0 或 1");
        }
        YcScript script = requireExists(id);
        boolean published = script.getPublishedVersionNo() != null;
        long currentRevision = script.getRegistryRevision();
        long nextRevision = currentRevision + 1L;

        LambdaUpdateWrapper<YcScript> uw = new LambdaUpdateWrapper<>();
        uw.eq(YcScript::getId, id)
                .eq(YcScript::getDelFlag, DEL_NORMAL)
                .eq(YcScript::getRegistryRevision, currentRevision)
                .set(YcScript::getEnable, enable)
                .set(YcScript::getRegistryRevision, nextRevision)
                .set(YcScript::getUpdateBy, SecurityContext.currentUsernameOrSystem())
                .set(YcScript::getUpdateTime, new Date());
        if (ycScriptMapper.update(null, uw) <= 0) {
            throw new EnginePlatformException(
                    EngineErrorCode.CONCURRENT_MODIFICATION, "脚本启停状态已变化，请刷新后重试");
        }

        if (!published) {
            return;
        }
        RegistrySyncAction action = enable == ENABLE_ON
                ? RegistrySyncAction.PUBLISH : RegistrySyncAction.UNLOAD;
        ruleClusterSyncPublisher.publishAfterCommit(
                new RegistrySyncEvent(RegistryResourceType.SCRIPT, action,
                        scriptCode(script), publishedVersion(script), script.getSourceHash(),
                        nextRevision, null, java.time.Instant.now()));
        log.info("script enable={} scriptCode={}", enable, script.getScriptCode());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "ids 不能为空");
        }
        ids.forEach(id -> resourceAccess.require(Type.SCRIPT, id, "script:edit"));
        List<YcScript> batchScripts = ycScriptMapper.selectList(new LambdaQueryWrapper<YcScript>()
                .in(YcScript::getId, ids).orderByAsc(YcScript::getId).last("FOR UPDATE"));
        Map<Long, YcScript> scriptMap = (batchScripts == null || batchScripts.isEmpty())
                ? Map.of()
                : batchScripts.stream().filter(Objects::nonNull)
                        .collect(Collectors.toMap(YcScript::getId, s -> s, (a, b) -> a));

        List<String> scriptCodesToCheck = new java.util.ArrayList<>();
        for (Long id : ids) {
            YcScript script = scriptMap.get(id);
            if (script != null && !DEL_DELETED.equals(script.getDelFlag())
                    && StringUtils.isNotBlank(script.getScriptCode())) {
                scriptCodesToCheck.add(script.getScriptCode());
            }
        }
        if (!scriptCodesToCheck.isEmpty()) {
            refIndexService.assertNotReferenced("SCRIPT", scriptCodesToCheck);
            retainedVersionReferenceService.assertNotReferenced("SCRIPT", scriptCodesToCheck);
        }

        for (Long id : ids) {
            YcScript script = scriptMap.get(id);
            if (script == null || DEL_DELETED.equals(script.getDelFlag())) {
                continue;
            }
            String originalId = script.getScriptCode();
            String deletedId = toDeletedUniqueName(originalId, script.getId());
            boolean wasPublished = script.getPublishedVersionNo() != null;

            LambdaUpdateWrapper<YcScript> uw = new LambdaUpdateWrapper<>();
            long currentRevision = script.getRegistryRevision();
            long nextRevision = currentRevision + 1L;
            uw.eq(YcScript::getId, id)
                    .eq(YcScript::getDelFlag, DEL_NORMAL)
                    .eq(YcScript::getRegistryRevision, currentRevision)
                    // Release the global script-code unique key.
                    .set(YcScript::getScriptCode, deletedId)
                    .set(YcScript::getDelFlag, DEL_DELETED)
                    .set(YcScript::getRegistryRevision, nextRevision)
                    .set(YcScript::getUpdateBy, SecurityContext.currentUsernameOrSystem())
                    .set(YcScript::getUpdateTime, new Date());
            if (ycScriptMapper.update(null, uw) <= 0) {
                throw new EnginePlatformException(
                        EngineErrorCode.CONCURRENT_MODIFICATION, "脚本删除状态已变化，请刷新后重试");
            }
            if (wasPublished) {
                ruleClusterSyncPublisher.publishAfterCommit(
                        new RegistrySyncEvent(RegistryResourceType.SCRIPT, RegistrySyncAction.UNLOAD,
                                scriptCode(script), publishedVersion(script), script.getSourceHash(),
                                nextRevision, null, java.time.Instant.now()));
            }
            log.info("script deleted: {} -> {}", originalId, deletedId);
        }
    }

    /** 软删占位名，释放唯一键（varchar(128)） */
    private static String toDeletedUniqueName(String name, Long id) {
        String base = name == null ? "" : name;
        String suffix = "__del_" + id;
        int max = 128;
        if (base.length() + suffix.length() <= max) {
            return base + suffix;
        }
        int keep = Math.max(0, max - suffix.length());
        return base.substring(0, keep) + suffix;
    }

    private void validateLanguage(String language) {
        if (StringUtils.isBlank(language)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "language 不能为空");
        }
        String normalized = normalizeLanguage(language);
        if (!LANGUAGE_WHITELIST.contains(normalized)) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "不支持的脚本语言: " + language + "，仅支持 groovy/js");
        }
    }

    private static String normalizeLanguage(String language) {
        return language.trim().toLowerCase(Locale.ROOT);
    }

    private static String scriptCode(YcScript script) {
        return script.getScriptCode();
    }

    private static String publishedVersion(YcScript script) {
        return script.getPublishedVersionNo() == null
                ? null : Integer.toString(script.getPublishedVersionNo());
    }

    private YcScript requireExists(Long id) {
        if (id == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "id 不能为空");
        }
        YcScript script = ycScriptMapper.selectById(id);
        if (script == null || DEL_DELETED.equals(script.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "脚本不存在: " + id);
        }
        return script;
    }
}
