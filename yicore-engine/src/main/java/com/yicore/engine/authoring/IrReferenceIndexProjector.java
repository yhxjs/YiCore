/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.authoring;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import cn.hutool.core.util.IdUtil;
import com.yicore.engine.domain.po.YcRefIndex;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcRefIndexMapper;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import com.yicore.runtime.ir.ScriptReference;
import com.yicore.runtime.ir.VariableDefinition;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;

/** Rebuilds query-only references from the normalized IR tree. */
@Component
@RequiredArgsConstructor
public class IrReferenceIndexProjector {
    private static final String SOURCE_DRAFT = "DRAFT";
    private static final String SOURCE_VERSION = "VERSION";
    private static final int DRAFT_VERSION = 0;

    private final YcRefIndexMapper refIndexMapper;

    public void rebuildDraftIndex(Long chainId, String chainName, IrDocument document) {
        if (chainId == null) {
            throw new IllegalArgumentException("chainId is required");
        }
        if (document != null && document.chain() != null) {
            lockReferences(document.chain().root());
        }
        refIndexMapper.delete(new LambdaQueryWrapper<YcRefIndex>()
                .eq(YcRefIndex::getChainId, chainId)
                .eq(YcRefIndex::getSource, SOURCE_DRAFT));
        if (document == null || document.chain() == null) {
            return;
        }
        projectIndex(chainId, chainName, SOURCE_DRAFT, DRAFT_VERSION, document);
    }

    public void projectVersionIndex(Long chainId, String chainName,
                                    Integer versionNo, IrDocument document) {
        if (chainId == null) {
            throw new IllegalArgumentException("chainId is required");
        }
        if (versionNo == null || versionNo <= 0) {
            throw new IllegalArgumentException("versionNo must be positive");
        }
        if (document == null || document.chain() == null) {
            return;
        }
        lockReferences(document.chain().root());
        projectIndex(chainId, chainName, SOURCE_VERSION, versionNo, document);
    }

    private void projectIndex(Long chainId, String chainName, String source,
                              Integer versionNo, IrDocument document) {
        Set<String> emitted = new HashSet<>();
        if (document.chain().variables() != null) {
            for (VariableDefinition variable : document.chain().variables()) {
                if (variable != null && variable.path() != null && !variable.path().isBlank()) {
                    emit(emitted, "VAR", "var:" + variable.path(), chainId, chainName,
                            source, versionNo);
                }
            }
        }
        visit(document.chain().root(), emitted, chainId, chainName, source, versionNo);
    }

    private void lockReferences(NodeDefinition root) {
        Set<String> scripts = new java.util.TreeSet<>();
        collectReferences(root, scripts);
        try {
            for (String code : scripts) {
                requireActive(refIndexMapper.lockScriptReference(code), "脚本", code);
            }
        } catch (DataAccessException failure) {
            if (failure instanceof PessimisticLockingFailureException
                    || failure.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode() == 3572) {
                throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                        "引用资源正在变更，请重试");
            }
            throw failure;
        }
    }

    private static void requireActive(String delFlag, String type, String code) {
        if (!"0".equals(delFlag)) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND,
                    type + "不存在或已删除: " + code);
        }
    }

    private static void collectReferences(NodeDefinition node, Set<String> scripts) {
        if (node == null) return;
        if (node.type() == NodeType.SCRIPT && node.scriptRef() != null
                && text(node.scriptRef().scriptCode())) {
            scripts.add(node.scriptRef().scriptCode());
        }
        node.children().forEach(child -> collectReferences(child, scripts));
        collectReferences(node.body(), scripts);
        collectReferences(node.condition(), scripts);
        collectReferences(node.thenBranch(), scripts);
        collectReferences(node.elseBranch(), scripts);
        node.cases().values().forEach(child -> collectReferences(child, scripts));
        collectReferences(node.defaultCase(), scripts);
        collectReferences(node.catchBody(), scripts);
        collectReferences(node.finallyBody(), scripts);
    }

    private void visit(NodeDefinition node, Set<String> emitted, Long chainId, String chainName,
                       String source, Integer versionNo) {
        if (node == null) {
            return;
        }
        if (node.type() == NodeType.SCRIPT) {
            ScriptReference reference = node.scriptRef();
            if (reference != null && text(reference.scriptCode()) && text(reference.version())) {
                emit(emitted, "SCRIPT", reference.scriptCode() + "@" + reference.version(),
                        chainId, chainName, source, versionNo);
            }
        } else if (node.type() == NodeType.COMPONENT_REF && node.componentRef() != null) {
            emit(emitted, "COMPONENT_REF", node.componentRef().code() + "@" + node.componentRef().version(),
                    chainId, chainName, source, versionNo);
        } else if (node.type() == NodeType.COMPONENT && "dataOperation".equals(node.component())) {
            String operation = String.valueOf(node.config().get("operationCode"));
            requireActive(refIndexMapper.lockOperationReference(operation), "数据操作", operation);
            emit(emitted, "DATA_OPERATION", operation + "@" + node.config().get("operationVersion"), chainId, chainName, source, versionNo);
        }
        node.children().forEach(child -> visit(child, emitted, chainId, chainName, source, versionNo));
        visit(node.body(), emitted, chainId, chainName, source, versionNo);
        visit(node.condition(), emitted, chainId, chainName, source, versionNo);
        visit(node.thenBranch(), emitted, chainId, chainName, source, versionNo);
        visit(node.elseBranch(), emitted, chainId, chainName, source, versionNo);
        node.cases().values().forEach(child ->
                visit(child, emitted, chainId, chainName, source, versionNo));
        visit(node.defaultCase(), emitted, chainId, chainName, source, versionNo);
        visit(node.catchBody(), emitted, chainId, chainName, source, versionNo);
        visit(node.finallyBody(), emitted, chainId, chainName, source, versionNo);
    }

    private void emit(Set<String> emitted, String type, String key,
                      Long chainId, String chainName, String source, Integer versionNo) {
        String identity = type + "\u0000" + key;
        if (!emitted.add(identity)) {
            return;
        }
        YcRefIndex row = new YcRefIndex();
        row.setId(IdUtil.getSnowflakeNextId());
        row.setRefType(type);
        row.setRefKey(key);
        row.setChainId(chainId);
        row.setChainName(chainName);
        row.setVersionNo(versionNo);
        row.setSource(source);
        if (refIndexMapper.insert(row) <= 0) {
            throw new EnginePlatformException(
                    EngineErrorCode.PERSISTENCE_FAILED, "引用索引写入失败");
        }
    }

    private static boolean text(String value) {
        return value != null && !value.isBlank();
    }
}
