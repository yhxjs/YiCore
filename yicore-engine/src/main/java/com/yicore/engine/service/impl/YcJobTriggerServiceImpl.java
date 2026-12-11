/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yicore.common.job.JobScheduler;
import com.yicore.common.job.JobProvider;
import com.yicore.common.job.JobTriggerSpec;
import com.yicore.common.job.LocalCronJobScheduler;
import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.domain.vo.YcJobTriggerVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.job.JobTriggerSyncCoordinator;
import com.yicore.engine.mapper.YcJobTriggerMapper;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.runtime.registry.PublishedRootEligibility;
import com.yicore.engine.service.YcJobTriggerService;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.security.ResourceAccessService.FlowColumn;
import com.yicore.engine.util.LikeKeywordEscapeUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;

/**
 * 定时触发配置：事务内只写数据库期望状态，提交后由协调器落地调度器。
 */
@Service
@RequiredArgsConstructor
public class YcJobTriggerServiceImpl implements YcJobTriggerService {

    private static final int DEL_NORMAL = 0;
    private static final int DEL_DELETED = 1;
    private static final int PAUSED = 1;
    private static final int RUNNING = 0;
    private static final String SYNC_NONE = "NONE";
    private static final String SYNC_PENDING = "PENDING";
    private static final String PROVIDER_LOCAL = "local";
    private static final String PROVIDER_XXL = "xxl";
    private static final String PROVIDER_NONE = "none";

    private final YcJobTriggerMapper mapper;
    private final JobScheduler jobScheduler;
    private final ObjectMapper objectMapper;
    private final JobTriggerSyncCoordinator coordinator;
    private final YcChainMapper chainMapper;
    private final ResourceAccessService resourceAccess;
    private final JdbcTemplate jdbc;

    @Override
    public List<YcJobTriggerVO> list(String jobKey) {
        resourceAccess.requireOperation("job:read");
        var query = new LambdaQueryWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getDelFlag, DEL_NORMAL)
                .like(StringUtils.isNotBlank(jobKey), YcJobTrigger::getJobKey,
                        LikeKeywordEscapeUtil.escape(jobKey))
                .orderByDesc(YcJobTrigger::getUpdateTime);
        resourceAccess.scopeFlowCode(query, FlowColumn.JOB, "job:read");
        List<YcJobTrigger> rows = mapper.selectList(query);
        return BeanUtil.copyToList(rows, YcJobTriggerVO.class);
    }

    @Override
    public YcJobTriggerVO getById(Long id) {
        var entity = requireExists(id);
        requireTarget(entity, "job:read");
        return BeanUtil.copyProperties(entity, YcJobTriggerVO.class);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long save(YcJobTriggerDTO dto) {
        if (dto == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "请求体不能为空");
        }
        if (dto.getChainId() == null || dto.getChainId() <= 0) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "chainId 必须为正整数");
        }
        JobProvider provider = requestedProvider(dto.getProvider());
        String zoneId = StringUtils.isNotBlank(dto.getZoneId()) ? dto.getZoneId().trim() : "Asia/Shanghai";
        String paramsJson = validateParamsJson(dto.getParamsJson());
        int paused = Boolean.TRUE.equals(dto.getPaused()) ? PAUSED : RUNNING;
        if (provider == JobProvider.LOCAL) {
            JobTriggerSpec candidate = new JobTriggerSpec();
            candidate.setJobKey(dto.getJobKey());
            candidate.setCron(dto.getCron());
            candidate.setZoneId(zoneId);
            try {
                LocalCronJobScheduler.validate(candidate);
            } catch (IllegalArgumentException invalid) {
                throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                        "本地调度配置无效: " + invalid.getMessage(), invalid);
            }
        }
        YcChain chain = chainMapper.selectById(dto.getChainId());
        requireSchedulableChain(chain, dto.getEnvironmentCode());

        YcJobTrigger entity;
        String previousJobKey = null;
        boolean isUpdate = dto.getId() != null;
        if (isUpdate) {
            entity = requireExistsForUpdate(dto.getId());
            requireTarget(entity, "job:manage");
            previousJobKey = entity.getJobKey();
            ensureJobKeyUnique(dto.getJobKey(), dto.getId());
            entity.setJobKey(dto.getJobKey().trim());
            entity.setChainId(dto.getChainId());
            entity.setChainCode(chain.getChainName());
            entity.setCron(dto.getCron().trim());
            entity.setZoneId(zoneId);
            entity.setParamsJson(paramsJson);
            entity.setEnvironmentCode(dto.getEnvironmentCode());
            entity.setExecutionUserId(com.yicore.common.security.SecurityContext.currentUserId());
            entity.setPaused(paused);
            entity.setProvider(provider.id());
            setDesiredSyncState(entity, provider);
            entity.setUpdateTime(new Date());
            persistUniqueJob(entity, true);
        } else {
            ensureJobKeyUnique(dto.getJobKey(), null);
            entity = new YcJobTrigger();
            entity.setJobKey(dto.getJobKey().trim());
            entity.setChainId(dto.getChainId());
            entity.setChainCode(chain.getChainName());
            entity.setCron(dto.getCron().trim());
            entity.setZoneId(zoneId);
            entity.setParamsJson(paramsJson);
            entity.setEnvironmentCode(dto.getEnvironmentCode());
            entity.setExecutionUserId(com.yicore.common.security.SecurityContext.currentUserId());
            entity.setPaused(paused);
            entity.setProvider(provider.id());
            setDesiredSyncState(entity, provider);
            entity.setDelFlag(DEL_NORMAL);
            entity.setCreateTime(new Date());
            entity.setUpdateTime(entity.getCreateTime());
            persistUniqueJob(entity, false);
        }

        requestSynchronization(entity, previousJobKey);
        return entity.getId();
    }

    private void requireSchedulableChain(YcChain chain, String environmentCode) {
        if (chain == null || !"0".equals(chain.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "任务目标链不存在");
        }
        resourceAccess.require(Type.FLOW, chain.getId(), "job:manage");
        resourceAccess.require(Type.FLOW, chain.getId(), "flow:execute");
        if (environmentCode == null || !environmentCode.matches("development|test|production")
                || !new PublishedRootEligibility(chainMapper).isEligible(chain)
                || jdbc.queryForObject("SELECT COUNT(*) FROM yc_flow_deployment WHERE chain_id = ? AND environment_code = ? AND deploy_status = 'DEPLOYED'", Integer.class, chain.getId(), environmentCode) != 1) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "任务目标必须在指定逻辑环境中已启用并完成晋级");
        }
    }


    @Override
    @Transactional(rollbackFor = Exception.class)
    public void pause(Long id) {
        YcJobTrigger entity = requireExistsForUpdate(id);
        requireTarget(entity, "job:manage");
        entity.setPaused(PAUSED);
        markPendingIfScheduled(entity);
        entity.setUpdateTime(new Date());
        mapper.updateById(entity);
        coordinator.request(entity.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resume(Long id) {
        YcJobTrigger entity = requireExistsForUpdate(id);
        requireTarget(entity, "job:manage");
        requireTarget(entity, "flow:execute");
        entity.setPaused(RUNNING);
        entity.setExecutionUserId(com.yicore.common.security.SecurityContext.currentUserId());
        markPendingIfScheduled(entity);
        entity.setUpdateTime(new Date());
        mapper.updateById(entity);
        coordinator.request(entity.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        YcJobTrigger entity = requireExistsForUpdate(id);
        requireTarget(entity, "job:manage");
        String previousJobKey = entity.getJobKey();
        entity.setDelFlag(DEL_DELETED);
        // 软删除后释放 job_key 唯一键，允许重建同名任务。
        entity.setJobKey(toDeletedUniqueJobKey(entity.getJobKey(), entity.getId()));
        markPendingIfScheduled(entity);
        entity.setUpdateTime(new Date());
        mapper.updateById(entity);
        requestSynchronization(entity, previousJobKey);
    }

    private void requestSynchronization(YcJobTrigger entity, String previousJobKey) {
        if (PROVIDER_LOCAL.equalsIgnoreCase(entity.getProvider()) && previousJobKey != null
                && !previousJobKey.equals(entity.getJobKey())) {
            coordinator.request(entity.getId(), previousJobKey);
        } else {
            coordinator.request(entity.getId());
        }
    }

    /** 软删占位 job_key，释放唯一键（varchar(64)） */
    private static String toDeletedUniqueJobKey(String jobKey, Long id) {
        String base = jobKey == null ? "" : jobKey;
        String suffix = "__del_" + id;
        int max = 64;
        if (base.length() + suffix.length() <= max) {
            return base + suffix;
        }
        int keep = Math.max(0, max - suffix.length());
        return base.substring(0, keep) + suffix;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void retrySync(Long id) {
        var entity = requireExistsForUpdate(id);
        requireTarget(entity, "job:manage");
        retrySync(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void retrySync(YcJobTrigger entity) {
        if (entity == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "任务配置不能为空");
        }
        // Reload before validating the provider: callers may hold a detached startup snapshot.
        entity = requireExistsForUpdate(entity.getId());
        if (PROVIDER_NONE.equalsIgnoreCase(entity.getProvider())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "本地调度无需同步 (provider=" + entity.getProvider() + ")");
        }
        if (!isXxlProvider(entity.getProvider()) && !PROVIDER_LOCAL.equalsIgnoreCase(entity.getProvider())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "不支持的 provider 同步: " + entity.getProvider());
        }
        markPendingIfScheduled(entity);
        entity.setUpdateTime(new Date());
        mapper.updateById(entity);
        coordinator.request(entity.getId());
    }

    @Override
    public List<YcJobTrigger> listActiveForSchedule() {
        return mapper.selectList(new LambdaQueryWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getDelFlag, DEL_NORMAL)
                .eq(YcJobTrigger::getPaused, RUNNING)
                .orderByAsc(YcJobTrigger::getId));
    }

    private static boolean isXxlProvider(String provider) {
        return PROVIDER_XXL.equalsIgnoreCase(provider);
    }

    private static void setDesiredSyncState(YcJobTrigger entity, JobProvider provider) {
        entity.setSyncStatus(provider == JobProvider.NONE ? SYNC_NONE : SYNC_PENDING);
        entity.setSyncMsg(null);
    }

    private static void markPendingIfScheduled(YcJobTrigger entity) {
        if (isXxlProvider(entity.getProvider()) || PROVIDER_LOCAL.equalsIgnoreCase(entity.getProvider())) {
            entity.setSyncStatus(SYNC_PENDING);
            entity.setSyncMsg(null);
        }
    }

    private JobProvider requestedProvider(String requested) {
        JobProvider configured = schedulerProvider();
        JobProvider provider;
        try {
            provider = StringUtils.isBlank(requested) ? configured : JobProvider.parse(requested);
        } catch (IllegalArgumentException unsupported) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, unsupported.getMessage(), unsupported);
        }
        if (provider != configured) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST,
                    "任务 provider=" + provider.id()
                            + " 与当前调度器 provider=" + configured.id() + " 不匹配");
        }
        return provider;
    }

    private JobProvider schedulerProvider() {
        JobProvider provider = jobScheduler.provider();
        if (provider == null) {
            throw new EnginePlatformException(
                    EngineErrorCode.REGISTRY_UNAVAILABLE,
                    "当前 JobScheduler 未声明 provider");
        }
        return provider;
    }

    private String validateParamsJson(String raw) {
        String normalized = StringUtils.isBlank(raw) ? "{}" : raw.trim();
        try {
            JsonNode node = objectMapper.readTree(normalized);
            if (node == null || !node.isObject()) {
                throw new EnginePlatformException(
                        EngineErrorCode.INVALID_REQUEST, "paramsJson 必须是 JSON 对象");
            }
            return normalized;
        } catch (EnginePlatformException failure) {
            throw failure;
        } catch (Exception malformed) {
            throw new EnginePlatformException(
                    EngineErrorCode.INVALID_REQUEST, "paramsJson 不是合法 JSON", malformed);
        }
    }

    public static JobTriggerSpec toSpec(YcJobTrigger entity) {
        JobTriggerSpec spec = new JobTriggerSpec();
        spec.setTriggerId(entity.getId());
        spec.setJobKey(entity.getJobKey());
        spec.setChainCode(entity.getChainCode());
        spec.setChainId(entity.getChainId());
        spec.setCron(entity.getCron());
        spec.setZoneId(entity.getZoneId());
        spec.setParamsJson(entity.getParamsJson());
        spec.setPaused(entity.getPaused() != null && entity.getPaused() == PAUSED);
        spec.setXxlJobId(entity.getXxlJobId());
        return spec;
    }

    private void ensureJobKeyUnique(String jobKey, Long excludeId) {
        LambdaQueryWrapper<YcJobTrigger> w = new LambdaQueryWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getJobKey, jobKey.trim())
                .eq(YcJobTrigger::getDelFlag, DEL_NORMAL);
        if (excludeId != null) {
            w.ne(YcJobTrigger::getId, excludeId);
        }
        Long cnt = mapper.selectCount(w);
        if (cnt != null && cnt > 0) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "jobKey 已存在: " + jobKey);
        }
    }

    private void persistUniqueJob(YcJobTrigger entity, boolean update) {
        try {
            if (update) mapper.updateById(entity);
            else mapper.insert(entity);
        } catch (DuplicateKeyException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                String message = cause.getMessage();
                if (message != null && message.matches(
                        "(?is).*\\bfor key\\s+['`\"](?:[a-z0-9_]+\\.)?uk_job_key['`\"].*")) {
                    throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                            "jobKey 已存在: " + entity.getJobKey(), failure);
                }
            }
            throw failure;
        }
    }

    private YcJobTrigger requireExists(Long id) {
        return requireExists(id, false);
    }

    private void requireTarget(YcJobTrigger entity, String permission) {
        resourceAccess.require(Type.FLOW, entity.getChainId(), permission);
    }

    private YcJobTrigger requireExistsForUpdate(Long id) {
        return requireExists(id, true);
    }

    private YcJobTrigger requireExists(Long id, boolean forUpdate) {
        if (id == null) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "id 不能为空");
        }
        YcJobTrigger row = forUpdate ? mapper.selectByIdForUpdate(id) : mapper.selectById(id);
        if (row == null || (row.getDelFlag() != null && row.getDelFlag() == DEL_DELETED)) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND,
                    "触发配置不存在: " + id);
        }
        return row;
    }
}
