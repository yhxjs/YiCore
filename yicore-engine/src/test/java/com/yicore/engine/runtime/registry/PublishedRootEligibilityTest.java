/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.mapper.YcChainMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublishedRootEligibilityTest {
    @Test
    void scheduledFingerprintQueryNeverSelectsDraftIrOrOtherPayloads() {
        var configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, "test"), YcChain.class);
        YcChainMapper mapper = mock(YcChainMapper.class);
        when(mapper.selectList(any())).thenAnswer(invocation -> {
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<YcChain> query = invocation.getArgument(0);
            String selected = query.getSqlSelect();
            org.junit.jupiter.api.Assertions.assertNotNull(selected,
                    "fingerprint must use an explicit projection rather than SELECT *");
            org.junit.jupiter.api.Assertions.assertFalse(selected.contains("ir_json"));
            for (String field : List.of("chain_name", "published_version_no", "registry_revision", "enable", "del_flag")) {
                org.junit.jupiter.api.Assertions.assertTrue(selected.contains(field), selected);
            }
            return List.of();
        });
        var loader = mock(RuntimeRegistryStartupLoader.class);
        when(loader.snapshot()).thenReturn(new RuntimeRegistrySnapshot(1, java.util.Map.of(),
                java.util.Map.of(), java.util.Map.of()));
        new RuntimeRegistryReconciler(loader, new PublishedRootEligibility(mapper))
                .reconcileScheduledWithGuard();
        org.mockito.Mockito.verify(mapper).selectList(any());
    }

    @Test
    void returnsOnlyEnabledNonDeletedChainsWithAPublishedPointer() {
        YcChain root = chain(1L, "root", 1, 7, "0");
        YcChain disabled = chain(2L, "disabled", 0, 3, "0");
        YcChain draft = chain(3L, "draft", 1, null, "0");
        YcChain deleted = chain(4L, "deleted", 1, 2, "2");
        YcChain invalidVersion = chain(5L, "invalid", 1, 0, "0");
        YcChain negativeVersion = chain(6L, "negative", 1, -1, "0");
        YcChainMapper mapper = mock(YcChainMapper.class);
        when(mapper.selectList(any())).thenReturn(
                List.of(root, disabled, draft, deleted, invalidVersion, negativeVersion));

        PublishedRootEligibility eligibility = new PublishedRootEligibility(mapper);

        assertEquals(List.of(root), eligibility.findEligibleRoots());
        assertEquals(List.of(new ChainArtifactKey("root", "7")), eligibility.eligibleKeys());
    }

    @Test
    void keepsDirtyAndDraftOnlyChainsThatStillHavePublishedPointers() {
        YcChain dirty = chain(7L, "dirty", 1, 2, "0");
        dirty.setPublishStatus("DIRTY");
        YcChain draftOnly = chain(8L, "draft-only", 1, 3, "0");
        draftOnly.setPublishStatus("DRAFT_ONLY");
        YcChain published = chain(9L, "published", 1, 4, "0");
        published.setPublishStatus("PUBLISHED");
        YcChainMapper mapper = mock(YcChainMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(dirty, draftOnly, published));

        assertEquals(List.of(dirty, draftOnly, published),
                new PublishedRootEligibility(mapper).findEligibleRoots());
    }

    private static YcChain chain(long id, String code, int enable, Integer published, String delFlag) {
        YcChain chain = new YcChain();
        chain.setId(id);
        chain.setChainName(code);
        chain.setEnable(enable);
        chain.setPublishedVersionNo(published);
        chain.setDelFlag(delFlag);
        return chain;
    }
}
