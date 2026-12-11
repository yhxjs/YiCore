/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.common.web.PageResult;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcTraceDetailVO;
import com.yicore.engine.domain.vo.YcTraceSummaryVO;

public interface YcTraceService {

    PageResult<YcExecLogVO> list(YcTraceQueryDTO queryDTO);

    YcTraceSummaryVO summary(YcTraceSummaryQueryDTO queryDTO);

    YcTraceDetailVO getByTraceId(String traceId);

    YcTraceDetailVO getByTraceId(String traceId, Integer afterStepOrder);
}
