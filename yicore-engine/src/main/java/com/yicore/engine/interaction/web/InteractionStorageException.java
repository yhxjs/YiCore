/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import org.springframework.dao.DataAccessException;

/** Webhook 存储依赖失败，与认证拒绝分开；operation 仅使用内部阶段名。 */
public final class InteractionStorageException extends RuntimeException {

    private final String operation;

    InteractionStorageException(String operation, DataAccessException cause) {
        super("交互服务暂时不可用", cause);
        this.operation = operation;
    }

    String operation() {
        return operation;
    }
}
