/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.dto.YcComponentTryRunRequest;
import com.yicore.engine.domain.vo.YcComponentTryRunResultVO;

public interface ComponentTryRunService {
    YcComponentTryRunResultVO tryRun(YcComponentTryRunRequest request);
}
