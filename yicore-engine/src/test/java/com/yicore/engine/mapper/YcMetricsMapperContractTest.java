/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YcMetricsMapperContractTest {

    @Test
    void overviewDurationBucketsAvoidWindowSorting() throws Exception {
        Method method = YcExecLogMapper.class.getMethod("selectDurationBuckets",
                Date.class, Date.class, String.class, String.class, com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        String sql = selectSql(method);

        assertTrue(sql.contains("LOG(duration_ms / 1000.0) / LOG(1.01)"));
        assertTrue(sql.contains("GROUP BY durationBucket"));
        assertFalse(sql.contains(" OVER ("));
    }

    @Test
    void chainDurationBucketsRemainGroupedByChain() throws Exception {
        Method method = YcExecLogMapper.class.getMethod("selectChainDurationBuckets",
                Date.class, Date.class, List.class, String.class, String.class, com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        String sql = selectSql(method);

        assertTrue(sql.contains("chain_name AS groupKey"));
        assertTrue(sql.contains("GROUP BY groupKey, durationBucket"));
        assertFalse(sql.contains(" OVER ("));
    }

    @Test
    void nodeDurationBucketsReadHotAndArchivedTerminalEvents() throws Exception {
        Method method = YcExecStepMapper.class.getMethod("selectNodeDurationBuckets",
                Date.class, Date.class, List.class, String.class, String.class, boolean.class, com.yicore.engine.security.ResourceAccessService.QueryScope.class, com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        String sql = selectSql(method);

        assertTrue(sql.contains("yc_exec_step_archive"));
        assertTrue(sql.contains("s.event_type IN ('NODE_SUCCEEDED', 'NODE_FAILED')"));
        assertTrue(sql.contains("GROUP BY chainCode, nodeId, durationBucket"));
        assertFalse(sql.contains(" OVER ("));
    }

    @Test
    void decisionRuleMetricsUseSummaryEvaluationsAndPermissionScopedArchivedEvents() throws Exception {
        Method method = YcExecStepMapper.class.getMethod("selectDecisionRuleMetrics", Date.class, Date.class,
                String.class, String.class, Integer.class,
                com.yicore.engine.security.ResourceAccessService.QueryScope.class,
                com.yicore.engine.security.ResourceAccessService.QueryScope.class);
        String sql = selectSql(method);

        assertTrue(sql.contains("decisionEvaluationStart"));
        assertTrue(sql.contains("decisionEvaluationSummary"));
        assertTrue(sql.contains("yc_exec_step_archive"));
        assertTrue(sql.contains("scope.environmentCode"));
        assertTrue(sql.contains("internalScope"));
        assertTrue(sql.contains("yc_resource_owner"));
    }

    private static String selectSql(Method method) {
        Select select = method.getAnnotation(Select.class);
        return String.join(" ", select.value())
                .replaceAll("\\s+", " ")
                .replace("( ", "(")
                .replace(" )", ")")
                .trim();
    }

}
