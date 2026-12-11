/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Data
@Validated
@ConfigurationProperties(prefix = "yicore.interaction")
public class InteractionProperties {

    private String masterKey = "";
    private Duration allowedClockSkew = Duration.ofMinutes(5);
    private Duration nonceTtl = Duration.ofMinutes(11);
    @Min(value = 1, message = "yicore.interaction.max-webhook-request-bytes must be in 1..2147483646")
    @Max(value = Integer.MAX_VALUE - 1, message = "yicore.interaction.max-webhook-request-bytes must be in 1..2147483646")
    private int maxWebhookRequestBytes = 1024 * 1024;

    @AssertTrue(message = "nonceTtl must exceed twice allowedClockSkew by at least one second and fit in microseconds")
    public boolean isReplayWindowCovered() {
        if (allowedClockSkew == null || allowedClockSkew.isNegative()
                || nonceTtl == null || nonceTtl.isNegative() || nonceTtl.isZero()) {
            return false;
        }
        try {
            nonceTtl.toNanos();
            return nonceTtl.compareTo(allowedClockSkew) > 0
                    && nonceTtl.minus(allowedClockSkew).minus(allowedClockSkew)
                    .compareTo(Duration.ofSeconds(1)) >= 0;
        } catch (ArithmeticException exception) {
            return false;
        }
    }
}
