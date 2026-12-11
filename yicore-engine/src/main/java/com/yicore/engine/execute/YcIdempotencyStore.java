/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import java.time.Duration;

/**
 * 规则链业务执行幂等存储（Redis NX + 快照）。
 */
public interface YcIdempotencyStore {

    /**
     * 首次占坑。
     *
     * @return true 若占坑成功，false 表示 key 已存在
     * @throws YcIdempotencyStoreException 存储不可用或请求无法判定
     */
    boolean tryBegin(String key, IdempotencyRecord pending, Duration ttl);

    /**
     * 读取快照；不存在时返回 null。
     *
     * @throws YcIdempotencyStoreException 存储不可用或记录损坏
     */
    IdempotencyRecord get(String key);

    /** Read the committed reservation while the caller holds the database admission mutex. */
    default IdempotencyRecord getForAdmission(String key) {
        return get(key);
    }

    /**
     * 仅在存活的占坑 execId 与 finalRecord.execId 相同且尚未终结时写入并刷新 TTL。
     * execId 是每次执行分配的 reservation 身份；迟到、缺失或已终结记录必须拒绝。
     *
     * @throws YcIdempotencyStoreException 存储不可用或终态无法写入
     */
    void complete(String key, IdempotencyRecord finalRecord, Duration ttl);

    /**
     * 删除幂等 key（如线程池拒绝后清理 PENDING）。
     *
     * @throws YcIdempotencyStoreException 存储不可用或记录无法删除
     */
    void remove(String key);
}
