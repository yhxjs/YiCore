/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.util;

import com.yicore.engine.domain.dto.YcMetricsDurationBucket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 基于有界耗时直方图计算 P50/P95/P99。 */
public final class DurationPercentileUtil {

    private DurationPercentileUtil() {
    }

    public record Summary(long population, Long p50, Long p95, Long p99,
                          boolean approximate) {
        public boolean p95Approximate() {
            return p95 != null && p95 > 1000;
        }
    }

    /** 0–1000 ms 精确，较大耗时使用宽度约 1% 的对数桶。 */
    public static Summary summarize(List<YcMetricsDurationBucket> buckets) {
        if (buckets == null || buckets.isEmpty()) {
            return new Summary(0, null, null, null, false);
        }
        List<YcMetricsDurationBucket> sorted = new ArrayList<>(buckets);
        sorted.sort(Comparator.comparingLong(YcMetricsDurationBucket::getDurationBucket));
        long population = sorted.stream().mapToLong(YcMetricsDurationBucket::getBucketCount).sum();
        if (population == 0) {
            return new Summary(0, null, null, null, false);
        }

        long p50Rank = (long) Math.ceil(population * 0.50);
        long p95Rank = (long) Math.ceil(population * 0.95);
        long p99Rank = (long) Math.ceil(population * 0.99);
        long seen = 0;
        Long p50 = null;
        Long p95 = null;
        Long p99 = null;
        for (YcMetricsDurationBucket bucket : sorted) {
            seen += bucket.getBucketCount();
            long index = bucket.getDurationBucket();
            long value = durationForBucket(index);
            if (p50 == null && seen >= p50Rank) {
                p50 = value;
            }
            if (p95 == null && seen >= p95Rank) {
                p95 = value;
            }
            if (p99 == null && seen >= p99Rank) {
                p99 = value;
            }
        }
        boolean approximate = p50 > 1000 || p95 > 1000 || p99 > 1000;
        return new Summary(population, p50, p95, p99, approximate);
    }

    private static long durationForBucket(long bucket) {
        if (bucket <= 1000) {
            return Math.max(0, bucket);
        }
        return Math.round(1000 * Math.pow(1.01, bucket - 1000.5));
    }
}
