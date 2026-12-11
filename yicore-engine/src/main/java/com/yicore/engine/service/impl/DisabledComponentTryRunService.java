/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.yicore.engine.domain.dto.YcComponentTryRunRequest;
import com.yicore.engine.domain.vo.YcComponentTryRunResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.service.ComponentTryRunService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Stable component execution boundary used when Runtime execution is disabled. */
@Service
@ConditionalOnProperty(prefix = "yicore.runtime", name = "enabled", havingValue = "false")
public final class DisabledComponentTryRunService implements ComponentTryRunService {

    @Override
    public YcComponentTryRunResultVO tryRun(YcComponentTryRunRequest request) {
        throw new EnginePlatformException(
                EngineErrorCode.REGISTRY_UNAVAILABLE,
                "Runtime execution is disabled");
    }
}
