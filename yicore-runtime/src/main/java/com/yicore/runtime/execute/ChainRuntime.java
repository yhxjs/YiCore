/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.ir.ChainDefinition;

import java.util.Map;

public interface ChainRuntime {
    /** 编译为可复用的不可变执行定义；定义非法时抛出编译异常，不执行节点。 */
    CompiledChain compile(ChainDefinition definition);

    /**
     * 同步执行一次链并返回终态，输入须为 Plain JSON 值；执行上下文由本次调用独占。
     * 调用方提供的 executor 仍由调用方关闭；默认实现只回收自己创建的执行器。
     * 超时和取消依赖节点遵守取消信号，任意 Java 插件不能被强制安全终止。
     */
    ExecutionResult execute(CompiledChain chain, Map<String, Object> input, ExecutionOptions options);
}
