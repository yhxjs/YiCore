/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

/** 资源引用索引查询、影响分析与删除防护。 */
public interface YcRefIndexService {

    /**
     * 若仍被链引用则抛平台异常。
     *
     * <p>版本化资源（SCRIPT）的索引键为 {@code code@version}，
     * 本检查同时匹配 {@code refKey} 精确值与 {@code refKey@} 前缀，
     * 因此任一版本的草稿引用都会阻塞删除。
     */
    void assertNotReferenced(String refType, String refKey);

    /**
     * 批量检查资源是否仍被链引用，若任一被引用则抛平台异常（消除 N+1 查询）。
     */
    void assertNotReferenced(String refType, java.util.Collection<String> refKeys);
}
