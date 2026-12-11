/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.engine.observability.OperationalMetrics;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.instrumentation.micrometer.v1_5.OpenTelemetryMeterRegistry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.export.CollectionRegistration;
import io.opentelemetry.sdk.metrics.export.MetricReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OperationalMetricsOpenTelemetryTest {
    @Test
    void idleInstancesExportAnActualZeroCounterDataPoint() {
        CapturingReader reader = new CapturingReader();
        try (OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setMeterProvider(
                SdkMeterProvider.builder().registerMetricReader(reader).build()).build()) {
            var registry = OpenTelemetryMeterRegistry.create(sdk);
            try {
                new OperationalMetrics(registry);
                var jobs = reader.registration.collectAllMetrics().stream()
                        .filter(metric -> metric.getName().equals("yicore.execution.jobs"))
                        .findFirst().orElseThrow();
                var points = jobs.getDoubleSumData().getPoints();
                assertEquals(1, points.size());
                var point = points.iterator().next();
                assertEquals(0, point.getValue());
                assertEquals("accepted", point.getAttributes().get(AttributeKey.stringKey("outcome")));
            } finally {
                registry.close();
            }
        }
    }

    private static final class CapturingReader implements MetricReader {
        private CollectionRegistration registration;

        @Override
        public void register(CollectionRegistration registration) { this.registration = registration; }

        @Override
        public AggregationTemporality getAggregationTemporality(InstrumentType type) {
            return AggregationTemporality.CUMULATIVE;
        }

        @Override
        public CompletableResultCode forceFlush() { return CompletableResultCode.ofSuccess(); }

        @Override
        public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }
}
