/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.dto.YcMetricsQueryDTO;
import com.yicore.engine.domain.vo.YcMetricsChainTopVO;
import com.yicore.engine.domain.vo.YcMetricsNodeTopVO;
import com.yicore.engine.domain.vo.YcMetricsOverviewVO;
import com.yicore.engine.domain.vo.YcMetricsTrendPointVO;
import com.yicore.engine.domain.vo.YcDecisionRuleMetricVO;

import java.util.List;

public interface YcMetricsService {

    YcMetricsOverviewVO overview(YcMetricsQueryDTO query);

    List<YcMetricsTrendPointVO> trend(YcMetricsQueryDTO query);

    List<YcMetricsChainTopVO> chainTop(YcMetricsQueryDTO query);

    List<YcMetricsNodeTopVO> nodeTop(YcMetricsQueryDTO query);

    List<YcDecisionRuleMetricVO> decisionRules(YcMetricsQueryDTO query);
}
