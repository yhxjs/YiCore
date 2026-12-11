/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

/**
 * 组件注册表：按 code 查找 {@link RuntimeComponent} 并枚举描述符。
 *
 * <p>code 冲突在注册期即失败（fail-fast）；{@link #find} 返回注册后的不可变视图，
 * 编译期与执行期都必须经由注册表解析组件，禁止绕过。
 */
public interface ComponentRegistry {
    RuntimeComponent require(String code);

    Optional<RuntimeComponent> find(String code);

    Collection<ComponentDescriptor> descriptors();

    Collection<EntrySnapshot> entriesSnapshot();

    record EntrySnapshot(RuntimeComponent component, ComponentDescriptor descriptor) {
        public EntrySnapshot {
            component = Objects.requireNonNull(component, "component");
            descriptor = Objects.requireNonNull(descriptor, "descriptor");
        }
    }
}
