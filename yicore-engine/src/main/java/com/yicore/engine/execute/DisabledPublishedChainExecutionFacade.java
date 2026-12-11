/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.domain.dto.YcExecuteOptions;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Stable execution boundary used when Runtime execution is disabled. */
@Component
@ConditionalOnProperty(prefix = "yicore.runtime", name = "enabled", havingValue = "false")
public final class DisabledPublishedChainExecutionFacade implements PublishedChainExecutionFacade {

    @Override
    public YcExecuteResult execute(
            String chainCode, Map<String, Object> input, YcExecuteOptions options) {
        if (options != null && options.getExecutionPhaseTracker() != null) {
            options.getExecutionPhaseTracker().markNotStarted();
        }
        throw new EnginePlatformException(
                EngineErrorCode.REGISTRY_UNAVAILABLE,
                "Runtime execution is disabled");
    }
}
