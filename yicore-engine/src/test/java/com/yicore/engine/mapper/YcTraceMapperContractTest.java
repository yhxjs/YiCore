/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertTrue;

class YcTraceMapperContractTest {

    @Test
    void tracePageUsesBoundFiltersAllAttentionCategoriesAndDeterministicRiskSort()
            throws Exception {
        Method method = YcExecLogMapper.class.getMethod(
                "selectTracePage", Page.class, YcTraceQueryDTO.class, long.class, com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        String sql = sql(method.getAnnotation(Select.class).value());

        assertTrue(sql.contains("trace_id = #{query.traceId}"));
        assertTrue(sql.contains("LIKE CONCAT('%', #{query.chainName}, '%')"));
        assertTrue(sql.contains("success = #{query.success}"));
        assertTrue(sql.contains("FAILED"));
        assertTrue(sql.contains("SLOW"));
        assertTrue(sql.contains("TRACE_ABNORMAL"));
        assertTrue(sql.contains("ATTENTION"));
        assertTrue(sql.contains("duration_ms &gt;= #{slowThresholdMs}"));
        assertTrue(sql.contains("trace_status IN ('INCOMPLETE', 'UNKNOWN')"));
        assertTrue(sql.contains("WHEN success = 0 THEN 0"));
        assertTrue(sql.contains("WHEN trace_status IN ('INCOMPLETE', 'UNKNOWN') THEN 1"));
        assertTrue(sql.contains("WHEN duration_ms &gt;= #{slowThresholdMs} THEN 2"));
        assertTrue(sql.contains("start_time DESC, id DESC"));
    }

    @Test
    void traceSummaryCountsIndependentCategoriesAndTheirDistinctUnion() throws Exception {
        Method method = YcExecLogMapper.class.getMethod(
                "selectTraceSummary", YcTraceSummaryQueryDTO.class, long.class, com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        String sql = sql(method.getAnnotation(Select.class).value());

        assertTrue(sql.contains("COUNT(*) AS totalCount"));
        assertTrue(sql.contains("AS failedCount"));
        assertTrue(sql.contains("AS slowCount"));
        assertTrue(sql.contains("AS abnormalCount"));
        assertTrue(sql.contains("AS attentionCount"));
        assertTrue(sql.contains("success = 0 OR duration_ms &gt;= #{slowThresholdMs}"));
        assertTrue(sql.contains("trace_status IN ('INCOMPLETE', 'UNKNOWN')"));
    }

    private static String sql(String[] fragments) {
        return String.join(" ", fragments).replaceAll("\\s+", " ").trim();
    }
}
