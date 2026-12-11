/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

@Data
@Validated
@ConfigurationProperties(prefix = "yicore.execution")
public class ExecutionProperties {
    /** 轮询、恢复、对账任务共享的调度池；租约心跳使用 worker 独立执行器。 */
    @Min(1)
    private int schedulerPoolSize = 6;
    @Valid
    private final Async async = new Async();
    @Valid
    private final Idempotency idempotency = new Idempotency();
    @Valid
    private final Callback callback = new Callback();

    @Data
    public static class Async {
        @Min(1)
        private int corePoolSize = 4;
        @Min(1)
        private int maxPoolSize = 16;
        @Min(0)
        private int queueCapacity = 200;
        @Min(1)
        private int maxPendingJobs = 10000;
        @Min(1)
        private int maxPendingJobsPerConsumer = 1000;
        @NotBlank
        private String threadNamePrefix = "yicore-exec-";
        @Min(1)
        private int maxAttempts = 3;
        private String backoffMs = "5000,30000,300000";
        private List<Duration> parsedBackoff = parseBackoff(backoffMs);
        @Positive
        private long leaseDurationMs = 60000;
        @Positive
        private long heartbeatDelayMs = 20000;
        @Positive
        private long pollDelayMs = 1000;
        @Positive
        private long recoveryDelayMs = 10000;
        @Positive
        private long shutdownGraceMs = 30000;

        public void setBackoffMs(String backoffMs) {
            List<Duration> parsed = parseBackoff(backoffMs);
            this.backoffMs = backoffMs;
            this.parsedBackoff = parsed;
        }

        public List<Duration> backoffMsList() {
            return parsedBackoff;
        }

        @AssertTrue(message = "corePoolSize must not exceed maxPoolSize")
        public boolean isPoolSizeRangeValid() {
            return corePoolSize <= maxPoolSize;
        }

        @AssertTrue(message = "heartbeatDelayMs must be less than leaseDurationMs")
        public boolean isHeartbeatBeforeLease() {
            return heartbeatDelayMs < leaseDurationMs;
        }
    }

    @Data
    public static class Idempotency {
        @Positive
        private int ttlHours = 24;
        private boolean failOpen = false;
    }

    @Data
    public static class Callback {
        @Positive
        private int connectTimeoutMs = 3000;
        @Positive
        private int readTimeoutMs = 5000;
        @Positive
        private int workerThreads = 2;
        @Positive
        private int maxInFlight = 100;
        @NotBlank
        private String threadNamePrefix = "yicore-callback-";
        @Min(1)
        private int maxAttempts = 3;
        private String backoffMs = "1000,5000,15000";
        private List<Duration> parsedBackoff = parseBackoff(backoffMs);
        @Positive
        private long leaseDurationMs = 60000;
        @Positive
        private long heartbeatDelayMs = 20000;
        @Positive
        private long pollDelayMs = 1000;
        @Positive
        private long recoveryDelayMs = 10000;
        @Positive
        private long shutdownGraceMs = 30000;

        public void setBackoffMs(String backoffMs) {
            List<Duration> parsed = parseBackoff(backoffMs);
            this.backoffMs = backoffMs;
            this.parsedBackoff = parsed;
        }

        public List<Duration> backoffMsList() {
            return parsedBackoff;
        }

        @AssertTrue(message = "callback heartbeatDelayMs must be less than leaseDurationMs")
        public boolean isHeartbeatBeforeLease() {
            return heartbeatDelayMs < leaseDurationMs;
        }

        @AssertTrue(message = "callback workerThreads must not exceed maxInFlight")
        public boolean isWorkerWithinCapacity() {
            return workerThreads <= maxInFlight;
        }
    }

    private static List<Duration> parseBackoff(String configured) {
        if (configured == null || configured.isBlank()) {
            throw new IllegalArgumentException("backoff sequence must not be blank");
        }
        String[] parts = configured.split(",", -1);
        Duration[] values = new Duration[parts.length];
        for (int index = 0; index < parts.length; index++) {
            String part = parts[index];
            String value = part.trim();
            if (value.isEmpty()) {
                throw new IllegalArgumentException("backoff sequence contains an empty value");
            }
            long millis;
            try {
                millis = Long.parseLong(value);
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException("backoff values must be milliseconds", failure);
            }
            if (millis < 0 || millis > Duration.ofDays(1).toMillis()) {
                throw new IllegalArgumentException(
                        "backoff values must be between 0 and 86400000 milliseconds");
            }
            values[index] = Duration.ofMillis(millis);
        }
        return List.of(values);
    }
}
