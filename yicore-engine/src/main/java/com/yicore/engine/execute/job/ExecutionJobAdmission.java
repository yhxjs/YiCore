/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.mapper.YcExecutionJobMapper;

/** Called within the enqueue/requeue transaction; the mutex is held until commit. */
final class ExecutionJobAdmission {
    private ExecutionJobAdmission() {
    }

    static void lock(YcExecutionJobMapper mapper) {
        if (!Integer.valueOf(1).equals(mapper.lockAdmission())) {
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                    "异步任务受理锁不可用");
        }
    }

    static void checkCapacity(YcExecutionJobMapper mapper,
                              ExecutionProperties properties, String consumerCode) {
        if (mapper.countPendingForAdmission() >= properties.getAsync().getMaxPendingJobs()
                || mapper.countConsumerPendingForAdmission(consumerCode)
                >= properties.getAsync().getMaxPendingJobsPerConsumer()) {
            throw new EnginePlatformException(EngineErrorCode.EXECUTION_CAPACITY_EXCEEDED,
                    "异步任务积压已达到受理上限，请稍后重试");
        }
    }
}
