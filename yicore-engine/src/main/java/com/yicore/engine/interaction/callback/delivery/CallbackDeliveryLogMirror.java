/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.mapper.YcExecLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
public final class CallbackDeliveryLogMirror {

    private static final Logger log =
            LoggerFactory.getLogger(CallbackDeliveryLogMirror.class);

    private final YcExecLogMapper execLogMapper;

    public CallbackDeliveryLogMirror(YcExecLogMapper execLogMapper) {
        this.execLogMapper = Objects.requireNonNull(execLogMapper, "execLogMapper");
    }

    public void update(Long execId, int attempts, String status) {
        if (execId == null) {
            return;
        }
        try {
            YcExecLog patch = new YcExecLog();
            patch.setId(execId);
            patch.setCallbackAttempts(Math.max(0, attempts));
            patch.setCallbackStatus(status);
            execLogMapper.updateById(patch);
        } catch (RuntimeException failure) {
            log.error("update callback delivery log mirror failed, execId={}: {}",
                    execId, failure.getMessage(), failure);
        }
    }
}
