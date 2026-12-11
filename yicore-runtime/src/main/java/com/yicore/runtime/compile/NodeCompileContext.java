/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.compile;

import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.VariableDefinition;

import java.util.List;
import java.util.Map;

interface NodeCompileContext {
    String loopTargetId();

    CompiledNode compile(NodeDefinition source);

    CompiledNode compileWithLoopTarget(NodeDefinition source, String loopTargetId);

    CompiledNode compileOptional(NodeDefinition source);

    List<CompiledNode> compileChildren(List<NodeDefinition> children);

    CompiledNode requireBody(NodeDefinition source, String loopTargetId);

    Map<String, CompiledNodeFactory.ComponentBinding> componentSnapshots();

    Map<String, VariableDefinition> variables();

    CompiledNodeFactory nodeFactory();

    TerminalNodeCompiler terminalNodes();


    CompiledNode resolveComponent(NodeDefinition source);

    CompileException failure(String code, String message, String nodeId);
}
