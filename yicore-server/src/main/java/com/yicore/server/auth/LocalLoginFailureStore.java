/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class LocalLoginFailureStore implements LoginFailureStore {
    private final Duration windowDuration;
    private final int maxWindows;
    private final Clock clock;
    /** 容量淘汰时尽量豁免的键前缀（如账号级 risk 键：重建成本高、是被攻击的目标状态）。 */
    private final String protectedKeyPrefix;
    private final Map<String, FailureWindow> windows = new LinkedHashMap<>();
    private final Map<String, Long> generations = new LinkedHashMap<>();

    LocalLoginFailureStore(Duration windowDuration, int maxWindows, Clock clock) {
        this(windowDuration, maxWindows, clock, null);
    }

    LocalLoginFailureStore(Duration windowDuration, int maxWindows, Clock clock,
                           String protectedKeyPrefix) {
        if (windowDuration == null || windowDuration.isZero() || windowDuration.isNegative()) {
            throw new IllegalArgumentException("windowDuration must be positive");
        }
        if (maxWindows < 1) {
            throw new IllegalArgumentException("maxWindows must be positive");
        }
        this.windowDuration = windowDuration;
        this.maxWindows = maxWindows;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.protectedKeyPrefix = protectedKeyPrefix;
    }

    @Override
    public synchronized long failures(String key) {
        FailureWindow current = current(key);
        return current == null ? 0 : current.failures();
    }

    @Override
    public synchronized long increment(String key) {
        FailureWindow current = current(key);
        if (current == null) {
            evictOldestAtCapacity();
            windows.put(key, new FailureWindow(clock.instant(), 1));
            return 1;
        }
        long failures = current.failures() + 1;
        windows.put(key, new FailureWindow(current.startedAt(), failures));
        return failures;
    }

    @Override
    public synchronized void remove(String key) {
        windows.remove(key);
    }

    @Override
    public synchronized long generation(String key) {
        return generations.getOrDefault(key, 0L);
    }

    @Override
    public synchronized long advanceGeneration(String key) {
        long next = Math.addExact(generation(key), 1L);
        generations.put(key, next);
        return next;
    }

    private FailureWindow current(String key) {
        FailureWindow window = windows.get(key);
        if (window != null
                && !clock.instant().isBefore(window.startedAt().plus(windowDuration))) {
            windows.remove(key);
            return null;
        }
        return window;
    }

    /** 容量满时先清过期窗口，再优先淘汰最旧的非保护键。 */
    private void evictOldestAtCapacity() {
        if (windows.size() < maxWindows) {
            return;
        }
        Instant cutoff = clock.instant().minus(windowDuration);
        windows.keySet().removeIf(key -> {
            FailureWindow window = windows.get(key);
            return window != null && window.startedAt().isBefore(cutoff);
        });
        if (windows.size() < maxWindows) {
            return;
        }
        Iterator<String> keys = windows.keySet().iterator();
        String fallback = null;
        while (keys.hasNext()) {
            String key = keys.next();
            if (protectedKeyPrefix != null && key.startsWith(protectedKeyPrefix)) {
                if (fallback == null) {
                    fallback = key;
                }
                continue;
            }
            keys.remove();
            return;
        }
        if (fallback != null) {
            windows.remove(fallback);
        }
    }

    private record FailureWindow(Instant startedAt, long failures) {
    }
}
