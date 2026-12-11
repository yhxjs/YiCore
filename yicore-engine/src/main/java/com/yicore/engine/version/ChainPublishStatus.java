/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

public final class ChainPublishStatus {

    public static final String DRAFT_ONLY = "DRAFT_ONLY";
    public static final String PUBLISHED = "PUBLISHED";
    public static final String DIRTY = "DIRTY";
    public static final String READY_TO_PUBLISH = "READY_TO_PUBLISH";
    public static final String VALIDATE_FAILED = "VALIDATE_FAILED";

    private ChainPublishStatus() {
    }
}
