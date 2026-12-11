/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public final class CancellationSource {
    private static final String DEFAULT_REASON = "Execution cancelled";

    private final AtomicReference<String> reason = new AtomicReference<>();
    private final CancellationToken token = new SourceToken();

    public CancellationToken token() {
        return token;
    }

    public boolean cancel(String requestedReason) {
        String stableReason = requestedReason == null || requestedReason.isBlank() ? DEFAULT_REASON : requestedReason;
        return reason.compareAndSet(null, stableReason);
    }

    private final class SourceToken implements CancellationToken {
        @Override
        public boolean isCancelled() {
            return reason.get() != null;
        }

        @Override
        public String reason() {
            return reason.get();
        }

        @Override
        public void throwIfCancelled(String nodeId) {
            String currentReason = reason.get();
            if (currentReason != null) {
                throw new RuntimeFailure(new ExecutionError(
                        ErrorCodes.RUNTIME_CANCELLED,
                        currentReason,
                        nodeId,
                        null,
                        ErrorCategory.CANCELLED,
                        false,
                        Map.of(),
                        List.of()
                ));
            }
        }
    }
}
