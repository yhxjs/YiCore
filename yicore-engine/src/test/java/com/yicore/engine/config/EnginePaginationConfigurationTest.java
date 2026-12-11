/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class EnginePaginationConfigurationTest {

    /**
     * 没有 PaginationInnerInterceptor 时 selectPage 既不加 LIMIT 也不执行 COUNT，
     * 列表接口会全表加载且 total 恒为 0。
     */
    @Test
    void selectPageIsBackedByTheMySqlPaginationInterceptor() {
        MybatisPlusInterceptor interceptor = new EngineAutoConfiguration().mybatisPlusInterceptor();

        List<InnerInterceptor> inners = interceptor.getInterceptors();
        assertEquals(1, inners.size());
        PaginationInnerInterceptor pagination =
                assertInstanceOf(PaginationInnerInterceptor.class, inners.get(0));
        assertEquals(DbType.MYSQL, pagination.getDbType());
    }
}
