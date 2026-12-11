/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.IrDocument;

/**
 * 严格 IR 的编译门面：把 {@link com.yicore.runtime.ir.IrDocument} 编译为可执行的
 * {@link CompiledChain}，并产出语义哈希（semanticHash）。
 *
 * <p>这是插件作者与引擎之间最重要的契约之一：编译必须<b>确定性</b>——同一文档
 * 在同一引擎版本下编译多次，产物与语义哈希必须完全一致；校验类问题
 * （契约/引用/limits）以 CompileException 报告，不产生部分编译产物。
 */
public interface RuntimeCompiler {
    CompiledChain compile(ChainDefinition definition);

    CompiledChain compile(IrDocument document);
}
