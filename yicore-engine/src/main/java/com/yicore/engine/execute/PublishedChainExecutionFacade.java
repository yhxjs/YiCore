/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.domain.dto.YcExecuteOptions;

import java.util.Map;

public interface PublishedChainExecutionFacade {
    YcExecuteResult execute(
            String chainCode, Map<String, Object> input, YcExecuteOptions options);
}
