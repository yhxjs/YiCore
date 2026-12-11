/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.util;

import com.yicore.engine.domain.dto.YcMetricsDurationBucket;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurationPercentileUtilTest {

    @Test
    void histogramEmptyReturnsNullPercentiles() {
        var result = DurationPercentileUtil.summarize(Collections.emptyList());
        assertEquals(0L, result.population());
        assertNull(result.p50());
        assertNull(result.p95());
        assertNull(result.p99());
        assertEquals(false, result.approximate());
    }

    @Test
    void histogramUsesPopulationWeightsAndKeepsShortDurationsExact() {
        var result = DurationPercentileUtil.summarize(List.of(
                bucket(90, 10), bucket(10, 90)));

        assertEquals(100L, result.population());
        assertEquals(10L, result.p50());
        assertEquals(90L, result.p95());
        assertEquals(90L, result.p99());
        assertEquals(false, result.approximate());
    }

    @Test
    void histogramMarksGeometricBucketsAsApproximate() {
        var result = DurationPercentileUtil.summarize(List.of(bucket(1001, 5), bucket(1000, 95)));

        assertEquals(1000L, result.p95());
        assertTrue(result.p99() > 1000 && result.p99() < 1010);
        assertTrue(result.approximate());
    }

    private static YcMetricsDurationBucket bucket(long index, long count) {
        YcMetricsDurationBucket bucket = new YcMetricsDurationBucket();
        bucket.setDurationBucket(index);
        bucket.setBucketCount(count);
        return bucket;
    }
}
