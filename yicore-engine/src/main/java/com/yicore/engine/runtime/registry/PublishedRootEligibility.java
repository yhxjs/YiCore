/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.mapper.YcChainMapper;

import java.util.List;
import java.util.Objects;

/** Selects executable roots independently from exact historical resolution. */
public final class PublishedRootEligibility {
    private static final String DEL_NORMAL = "0";

    private final YcChainMapper chainMapper;

    public PublishedRootEligibility(YcChainMapper chainMapper) {
        this.chainMapper = Objects.requireNonNull(chainMapper, "chainMapper");
    }

    public List<YcChain> findEligibleRoots() {
        return findEligibleRoots(false);
    }

    public List<YcChain> findEligibleRootFingerprints() {
        return findEligibleRoots(true);
    }

    private List<YcChain> findEligibleRoots(boolean fingerprintOnly) {
        LambdaQueryWrapper<YcChain> query = new LambdaQueryWrapper<YcChain>()
                .eq(YcChain::getEnable, 1)
                .isNotNull(YcChain::getPublishedVersionNo)
                .eq(YcChain::getDelFlag, DEL_NORMAL);
        if (fingerprintOnly) {
            query.select(YcChain::getChainName, YcChain::getPublishedVersionNo,
                    YcChain::getRegistryRevision, YcChain::getEnable, YcChain::getDelFlag);
        }
        List<YcChain> rows = chainMapper.selectList(query);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .filter(PublishedRootEligibility::isEligibleRow)
                .toList();
    }

    public List<ChainArtifactKey> eligibleKeys() {
        return findEligibleRoots().stream()
                .map(chain -> new ChainArtifactKey(
                        chain.getChainName(), Integer.toString(chain.getPublishedVersionNo())))
                .toList();
    }

    public boolean isEligible(YcChain chain) {
        return isEligibleRow(chain);
    }

    private static boolean isEligibleRow(YcChain chain) {
        return chain != null
                && Integer.valueOf(1).equals(chain.getEnable())
                && chain.getPublishedVersionNo() != null
                && chain.getPublishedVersionNo() > 0
                && DEL_NORMAL.equals(chain.getDelFlag())
                && chain.getChainName() != null
                && !chain.getChainName().isBlank();
    }
}
