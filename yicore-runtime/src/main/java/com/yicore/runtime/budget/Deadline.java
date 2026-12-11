/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.budget;

import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class Deadline {
    private static final Duration UNLIMITED_REMAINING = Duration.ofMillis(Long.MAX_VALUE);

    private final Clock clock;
    private final Instant instant;
    private final boolean unlimited;

    private Deadline(Clock clock, Instant instant, boolean unlimited) {
        this.clock = clock;
        this.instant = instant;
        this.unlimited = unlimited;
    }

    public static Deadline after(Duration duration, Clock clock) {
        Objects.requireNonNull(duration, "duration");
        Objects.requireNonNull(clock, "clock");
        if (duration.isNegative()) {
            throw new IllegalArgumentException("duration must not be negative");
        }
        return new Deadline(clock, clock.instant().plus(duration), false);
    }

    public static Deadline at(Instant instant, Clock clock) {
        return new Deadline(Objects.requireNonNull(clock, "clock"),
                Objects.requireNonNull(instant, "instant"), false);
    }

    public static Deadline unlimited(Clock clock) {
        Objects.requireNonNull(clock, "clock");
        return new Deadline(clock, Instant.MAX, true);
    }

    public Instant instant() {
        return instant;
    }

    public Duration remaining() {
        if (unlimited) {
            return UNLIMITED_REMAINING;
        }
        Duration remaining = Duration.between(clock.instant(), instant);
        return remaining.isNegative() ? Duration.ZERO : remaining;
    }

    public boolean isExpired() {
        return !unlimited && !clock.instant().isBefore(instant);
    }

    public void throwIfExpired(String nodeId) {
        if (isExpired()) {
            throw new RuntimeFailure(new ExecutionError(
                    ErrorCodes.RUNTIME_TIMEOUT,
                    "Execution deadline exceeded",
                    nodeId,
                    null,
                    ErrorCategory.TIMEOUT,
                    false,
                    Map.of(),
                    List.of()
            ));
        }
    }
}
