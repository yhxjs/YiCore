/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationToken;

import java.util.Objects;

/**
 * 组合取消令牌：父链取消与 WHEN 分支本地取消任一触发即视为已取消；
 * {@link #reason()} 优先返回父级原因。WHEN 并行路径与组件超时路径共用，
 * 因此收敛为包级单一定义，避免多份实现语义漂移。
 */
record BranchCancellationToken(
        CancellationToken parent,
        CancellationToken local
) implements CancellationToken {
    BranchCancellationToken {
        Objects.requireNonNull(parent, "parent");
        Objects.requireNonNull(local, "local");
    }

    @Override
    public boolean isCancelled() {
        return parent.isCancelled() || local.isCancelled();
    }

    @Override
    public String reason() {
        return parent.isCancelled() ? parent.reason() : local.reason();
    }

    @Override
    public void throwIfCancelled(String nodeId) {
        parent.throwIfCancelled(nodeId);
        local.throwIfCancelled(nodeId);
    }
}
