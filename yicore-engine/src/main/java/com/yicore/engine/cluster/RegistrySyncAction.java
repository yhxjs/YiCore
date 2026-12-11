/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.cluster;

/** Event action is only a wake-up hint; database state remains authoritative. */
public enum RegistrySyncAction {
    PUBLISH,
    UNLOAD
}
