/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

public record UiViewport(double x, double y, double zoom) {
    public UiViewport {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(zoom) || zoom <= 0) {
            throw new IllegalArgumentException("UI viewport must have finite coordinates and positive zoom");
        }
    }
}
