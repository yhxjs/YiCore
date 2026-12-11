/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.yicore.common.job.JobSyncResult;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.mapper.YcJobTriggerMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Date;
import java.util.List;

import static com.yicore.engine.job.JobTriggerSyncProperties.FAILED;
import static com.yicore.engine.job.JobTriggerSyncProperties.PENDING;
import static com.yicore.engine.job.JobTriggerSyncProperties.SYNCED;
import static com.yicore.engine.job.JobTriggerSyncProperties.SYNCING;

@Repository
@RequiredArgsConstructor
public class JobTriggerSyncRepository {

    private static final String PROVIDER_XXL = "xxl";
    private static final int MAX_MESSAGE_LENGTH = 500;

    private final YcJobTriggerMapper mapper;

    public YcJobTrigger findByIdForUpdate(Long id) {
        return mapper.selectByIdForUpdate(id);
    }

    public YcJobTrigger findActiveByJobKey(String jobKey) {
        return mapper.selectOne(new LambdaQueryWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getJobKey, jobKey)
                .eq(YcJobTrigger::getDelFlag, 0));
    }

    public List<Long> findCandidateIds(Date retryBefore, Date staleBefore, int batchSize) {
        // Recheck active SYNCED rows: an Admin request can finish after its client times out.
        int limit = Math.max(1, Math.min(batchSize, 1_000));
        List<YcJobTrigger> rows = mapper.selectList(
                new LambdaQueryWrapper<YcJobTrigger>()
                        .select(YcJobTrigger::getId)
                        .in(YcJobTrigger::getProvider, PROVIDER_XXL, "local")
                        .and(status -> status
                                .eq(YcJobTrigger::getSyncStatus, PENDING)
                                .or(failed -> failed
                                        .eq(YcJobTrigger::getSyncStatus, FAILED)
                                        .le(YcJobTrigger::getUpdateTime, retryBefore))
                                .or(stale -> stale
                                        .eq(YcJobTrigger::getSyncStatus, SYNCING)
                                        .le(YcJobTrigger::getUpdateTime, staleBefore))
                                .or(synced -> synced
                                        .eq(YcJobTrigger::getProvider, PROVIDER_XXL)
                                        .eq(YcJobTrigger::getSyncStatus, SYNCED)
                                        .eq(YcJobTrigger::getDelFlag, 0)
                                        .le(YcJobTrigger::getUpdateTime, retryBefore)))
                        .orderByAsc(YcJobTrigger::getUpdateTime)
                        .orderByAsc(YcJobTrigger::getId)
                        .last("LIMIT " + limit));
        return rows.stream().map(YcJobTrigger::getId).toList();
    }

    public YcJobTrigger claim(Long id, Date retryBefore, Date staleBefore, Date now) {
        LambdaUpdateWrapper<YcJobTrigger> update = new LambdaUpdateWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getId, id)
                .eq(YcJobTrigger::getProvider, PROVIDER_XXL)
                .and(status -> status
                        .eq(YcJobTrigger::getSyncStatus, PENDING)
                        .or(failed -> failed
                                .eq(YcJobTrigger::getSyncStatus, FAILED)
                                .le(YcJobTrigger::getUpdateTime, retryBefore))
                        .or(stale -> stale
                                .eq(YcJobTrigger::getSyncStatus, SYNCING)
                                .le(YcJobTrigger::getUpdateTime, staleBefore))
                        .or(synced -> synced
                                .eq(YcJobTrigger::getSyncStatus, SYNCED)
                                .eq(YcJobTrigger::getDelFlag, 0)
                                .le(YcJobTrigger::getUpdateTime, retryBefore)))
                .set(YcJobTrigger::getSyncStatus, SYNCING)
                .set(YcJobTrigger::getSyncMsg, null)
                .set(YcJobTrigger::getUpdateTime, now);
        return mapper.update(null, update) == 1 ? mapper.selectById(id) : null;
    }

    public void complete(Long id, JobSyncResult result, Date now) {
        LambdaUpdateWrapper<YcJobTrigger> update = new LambdaUpdateWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getId, id)
                .eq(YcJobTrigger::getSyncStatus, SYNCING)
                .set(YcJobTrigger::getSyncStatus, result.getStatus())
                .set(YcJobTrigger::getSyncMsg,
                        result.isSuccess() ? null : truncate(result.getMessage()))
                .set(YcJobTrigger::getUpdateTime, now);
        if (result.getXxlJobId() != null) {
            update.set(YcJobTrigger::getXxlJobId, result.getXxlJobId());
        }
        mapper.update(null, update);
    }

    public void fail(Long id, Long xxlJobId, String message, Date now) {
        LambdaUpdateWrapper<YcJobTrigger> update = new LambdaUpdateWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getId, id)
                .eq(YcJobTrigger::getSyncStatus, SYNCING)
                .set(YcJobTrigger::getSyncStatus, FAILED)
                .set(YcJobTrigger::getSyncMsg, truncate(message))
                .set(YcJobTrigger::getUpdateTime, now);
        if (xxlJobId != null) {
            update.set(YcJobTrigger::getXxlJobId, xxlJobId);
        }
        mapper.update(null, update);
    }

    /** Called while the coordinator holds this LOCAL row's transaction lock. */
    public void completeLocal(Long id, boolean success, String message, Date now) {
        mapper.update(null, new LambdaUpdateWrapper<YcJobTrigger>()
                .eq(YcJobTrigger::getId, id)
                .eq(YcJobTrigger::getProvider, "local")
                .set(YcJobTrigger::getSyncStatus, success ? SYNCED : FAILED)
                .set(YcJobTrigger::getSyncMsg, success ? null : truncate(message))
                .set(YcJobTrigger::getUpdateTime, now));
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= MAX_MESSAGE_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_MESSAGE_LENGTH);
    }
}
