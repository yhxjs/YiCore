/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.mapper.YcJobTriggerMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobTriggerSyncRepositoryTest {

    @BeforeAll
    static void initializeTableMetadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                YcJobTrigger.class);
    }

    @Test
    void findCandidateIdsReturnsOnlyTheBoundedProjection() {
        YcJobTriggerMapper mapper = mock(YcJobTriggerMapper.class);
        YcJobTrigger first = new YcJobTrigger();
        first.setId(2L);
        YcJobTrigger second = new YcJobTrigger();
        second.setId(3L);
        when(mapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(first, second));
        JobTriggerSyncRepository repository = new JobTriggerSyncRepository(mapper);

        List<Long> ids = repository.findCandidateIds(
                new Date(1_000L), new Date(2_000L), 2);

        assertEquals(List.of(2L, 3L), ids);
        ArgumentCaptor<LambdaQueryWrapper<YcJobTrigger>> query =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(mapper).selectList(query.capture());
        String targetSql = query.getValue().getTargetSql().toLowerCase();
        assertTrue(targetSql.contains("limit 2"));
        String segment = query.getValue().getSqlSegment().toLowerCase();
        assertTrue(segment.contains("provider"));
        assertTrue(segment.contains("sync_status"));
        assertTrue(segment.contains("update_time"));
    }

    @Test
    void claimDoesNotLoadRowWhenConditionalUpdateLosesRace() {
        YcJobTriggerMapper mapper = mock(YcJobTriggerMapper.class);
        when(mapper.update(any(), any(LambdaUpdateWrapper.class))).thenReturn(0);
        JobTriggerSyncRepository repository = new JobTriggerSyncRepository(mapper);

        YcJobTrigger claimed = repository.claim(
                9L, new Date(1_000L), new Date(2_000L), new Date(3_000L));

        assertNull(claimed);
        verify(mapper, never()).selectById(9L);
    }

    @Test
    void claimLoadsFreshRowOnlyAfterWinningConditionalUpdate() {
        YcJobTriggerMapper mapper = mock(YcJobTriggerMapper.class);
        YcJobTrigger row = new YcJobTrigger();
        row.setId(9L);
        when(mapper.update(any(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(mapper.selectById(9L)).thenReturn(row);
        JobTriggerSyncRepository repository = new JobTriggerSyncRepository(mapper);

        YcJobTrigger claimed = repository.claim(
                9L, new Date(1_000L), new Date(2_000L), new Date(3_000L));

        assertSame(row, claimed);
    }
}
