/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.action.ActionRegistry;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import com.yicore.engine.version.ChainPublishStatus;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentDescriptor;
import com.yicore.runtime.component.ComponentRegistry;
import com.yicore.runtime.ir.IrDocument;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.ir.NodeType;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Validates all external references reachable from an immutable IR document.
 *
 * <p>The platform service owns transaction/CAS/report orchestration; this
 * service owns the reference graph traversal and registry lookups.</p>
 */
@Slf4j
@Service
public class IrReferenceValidationService {

    private static final String DEL_NORMAL = "0";
    private static final int ENABLED = 1;
    private static final String REF_COMPONENT = "COMPONENT";
    private static final String REF_PERMISSION = "PERMISSION";
    private static final String REF_ACTION = "ACTION";
    private static final String REF_SCRIPT = "SCRIPT";

    private final YcScriptMapper scriptMapper;
    private final YcScriptVersionMapper scriptVersionMapper;
    private final ComponentRegistry componentRegistry;
    private final ActionRegistry actionRegistry;

    public IrReferenceValidationService(
            YcScriptMapper scriptMapper,
            YcScriptVersionMapper scriptVersionMapper,
            ComponentRegistry componentRegistry,
            ActionRegistry actionRegistry) {
        this.scriptMapper = Objects.requireNonNull(scriptMapper, "scriptMapper");
        this.scriptVersionMapper = Objects.requireNonNull(scriptVersionMapper, "scriptVersionMapper");
        this.componentRegistry = Objects.requireNonNull(componentRegistry, "componentRegistry");
        this.actionRegistry = Objects.requireNonNull(actionRegistry, "actionRegistry");
    }

    public void validate(IrDocument document, List<ValidateIssue> issues) {
        if (document == null || document.chain() == null || document.chain().root() == null) {
            return;
        }
        ValidationPreload preload = preload(document);
        checkDependencies(document.chain().root(), document, issues, new HashSet<>(), preload);
    }

    public void requirePublicationReferences(IrDocument document) {
        var issues = new java.util.ArrayList<ValidateIssue>();
        validate(document, issues);
        if (issues.stream().anyMatch(issue -> "ERROR".equals(issue.getSeverity())))
            throw new com.yicore.common.exception.BizException(409, "发布依赖或节点权限已变化，请重新校验");
    }

    private void checkDependencies(NodeDefinition node, IrDocument document,
                                   List<ValidateIssue> issues, Set<String> visited,
                                   ValidationPreload preload) {
        if (node == null || !visited.add(node.id())) {
            return;
        }
        if (node.type() == NodeType.COMPONENT) {
            checkComponent(node, issues, preload);
        } else if (node.type() == NodeType.SCRIPT) {
            checkScript(node, issues, preload);

        }
        for (NodeDefinition child : node.children()) {
            checkDependencies(child, document, issues, visited, preload);
        }
        checkDependencies(node.body(), document, issues, visited, preload);
        checkDependencies(node.condition(), document, issues, visited, preload);
        checkDependencies(node.thenBranch(), document, issues, visited, preload);
        checkDependencies(node.elseBranch(), document, issues, visited, preload);
        for (NodeDefinition child : node.cases().values()) {
            checkDependencies(child, document, issues, visited, preload);
        }
        checkDependencies(node.defaultCase(), document, issues, visited, preload);
        checkDependencies(node.catchBody(), document, issues, visited, preload);
        checkDependencies(node.finallyBody(), document, issues, visited, preload);
    }

    private void checkComponent(NodeDefinition node, List<ValidateIssue> issues,
                                ValidationPreload preload) {
        String code = StringUtils.trimToNull(node.component());
        if (code == null) {
            issues.add(ValidateIssue.error("COMPONENT_MISSING", "组件编码不能为空",
                    node.id(), REF_COMPONENT, null));
            return;
        }
        Optional<?> found;
        try {
            found = componentRegistry.find(code);
        } catch (RuntimeException failure) {
            issues.add(ValidateIssue.error("COMPONENT_REGISTRY_UNAVAILABLE",
                    "组件注册表不可用: " + code, node.id(), REF_COMPONENT, code));
            return;
        }
        if (found == null || found.isEmpty()) {
            issues.add(ValidateIssue.error("COMPONENT_MISSING", "组件未注册: " + code,
                    node.id(), REF_COMPONENT, code));
            return;
        }
        ComponentDescriptor descriptor = findDescriptor(code);
        if (descriptor != null) {
            checkRequiredConfig(node, descriptor.contract(), issues);
        }
        checkPermission(node, issues);
        if (found.get() instanceof com.yicore.engine.dataaccess.DataOperationComponent operation) {
            try { operation.validateReference(node.config()); }
            catch (RuntimeException failure) { issues.add(ValidateIssue.error("DATA_OPERATION_INVALID", "数据操作版本、哈希或连接不可用", node.id(), "DATA_OPERATION", String.valueOf(node.config().get("operationCode")))); }
        }
        if ("actionTrigger".equals(code)) {
            checkAction(node, issues);
        }
    }

    private void checkRequiredConfig(NodeDefinition node, ComponentContract contract,
                                     List<ValidateIssue> issues) {
        if (contract == null || contract.configSchema() == null) {
            return;
        }
        Object required = contract.configSchema().get("required");
        if (!(required instanceof Collection<?> fields)) {
            return;
        }
        for (Object field : fields) {
            if (!(field instanceof String name) || name.isBlank()) {
                continue;
            }
            Object value = node.config().get(name);
            if (!node.inputMap().containsKey(name) && (value == null || value instanceof String text && text.isBlank())) {
                issues.add(ValidateIssue.error("CONFIG_REQUIRED",
                        "组件配置缺少必填字段 " + name, node.id(), REF_COMPONENT,
                        node.component() + "." + name));
            }
        }
    }

    private void checkPermission(NodeDefinition node, List<ValidateIssue> issues) {
        Object permission = node.config().get("permission");
        if (permission == null) {
            permission = node.config().get("permissionCode");
        }
        if (permission instanceof String value && !value.isBlank()) {
            LoginUser user = SecurityContext.get();
            if (user == null) {
                issues.add(ValidateIssue.error("PERMISSION_REQUIRED",
                        "执行该节点需要调用者权限: " + value, node.id(), REF_PERMISSION, value));
            } else if (user.getPermissions() == null || !user.getPermissions().contains(value)) {
                issues.add(ValidateIssue.error("PERMISSION_DENIED",
                        "调用者缺少节点所需权限: " + value, node.id(), REF_PERMISSION, value));
            }
        }
    }

    private void checkAction(NodeDefinition node, List<ValidateIssue> issues) {
        String subject = text(node.config().get("subjectCode"));
        String action = text(node.config().get("actionCode"));
        if (subject == null || action == null) {
            issues.add(ValidateIssue.error("ACTION_CONFIG_INVALID", "动作主体和动作编码不能为空",
                    node.id(), REF_ACTION, subject + "." + action));
            return;
        }
        try {
            if (actionRegistry.getAction(subject, action) == null) {
                issues.add(ValidateIssue.error("ACTION_NOT_REGISTERED",
                        "未注册的动作: " + subject + "." + action,
                        node.id(), REF_ACTION, subject + "." + action));
            }
        } catch (RuntimeException failure) {
            issues.add(ValidateIssue.error("ACTION_REGISTRY_UNAVAILABLE",
                    "动作注册表不可用: " + subject + "." + action,
                    node.id(), REF_ACTION, subject + "." + action));
        }
    }

    private void checkScript(NodeDefinition node, List<ValidateIssue> issues,
                             ValidationPreload preload) {
        if (node.scriptRef() == null || StringUtils.isBlank(node.scriptRef().scriptCode())
                || StringUtils.isBlank(node.scriptRef().version())) {
            issues.add(ValidateIssue.error("SCRIPT_CONFIG_INVALID", "脚本引用不完整",
                    node.id(), REF_SCRIPT, null));
            return;
        }
        Integer versionNo = parseVersion(node.scriptRef().version());
        if (versionNo == null) {
            issues.add(ValidateIssue.error("SCRIPT_VERSION_INVALID", "脚本版本必须为正整数",
                    node.id(), REF_SCRIPT, node.scriptRef().scriptCode()));
            return;
        }
        String scriptCode = node.scriptRef().scriptCode();
        YcScript script = preload != null ? preload.scripts().get(scriptCode) : null;
        if (script == null) {
            script = selectScript(scriptCode);
        }
        if (script == null || !DEL_NORMAL.equals(script.getDelFlag())) {
            issues.add(ValidateIssue.error("SCRIPT_MISSING", "脚本不存在或已删除: "
                    + scriptCode, node.id(), REF_SCRIPT, scriptCode));
            return;
        }
        if (!Objects.equals(script.getEnable(), ENABLED)
                || !Objects.equals(script.getPublishedVersionNo(), versionNo)
                || !ChainPublishStatus.PUBLISHED.equals(script.getPublishStatus())) {
            issues.add(ValidateIssue.error("SCRIPT_NOT_PUBLISHED",
                    "脚本版本未成功发布或已停用: " + scriptCode + "@" + versionNo,
                    node.id(), REF_SCRIPT, scriptCode + "@" + versionNo));
            return;
        }
        YcScriptVersion sourceVersion = null;
        String vKey = script.getId() + "@" + versionNo;
        if (preload != null) {
            sourceVersion = preload.scriptVersions().get(vKey);
        }
        if (sourceVersion == null) {
            sourceVersion = scriptVersionMapper.selectOne(
                    new LambdaQueryWrapper<YcScriptVersion>()
                            .eq(YcScriptVersion::getScriptId, script.getId())
                            .eq(YcScriptVersion::getVersionNo, versionNo)
                            .last("LIMIT 1"));
        }
        if (sourceVersion == null) {
            issues.add(ValidateIssue.error("SCRIPT_VERSION_MISSING",
                    "脚本不可变版本不存在: " + scriptCode + "@" + versionNo,
                    node.id(), REF_SCRIPT, scriptCode + "@" + versionNo));
        }
    }

    private ValidationPreload preload(IrDocument document) {
        Set<String> scriptCodes = new LinkedHashSet<>();
        collectReferences(document.chain().root(), scriptCodes, new HashSet<>());
        Map<String, YcScript> scripts = new HashMap<>();
        Map<String, YcScriptVersion> scriptVersions = new HashMap<>();
        if (!scriptCodes.isEmpty()) {
            try {
                List<YcScript> scriptList = scriptMapper.selectList(new LambdaQueryWrapper<YcScript>()
                        .in(YcScript::getScriptCode, scriptCodes)
                        .eq(YcScript::getDelFlag, DEL_NORMAL));
                if (scriptList != null) {
                    Set<Long> scriptIds = new HashSet<>();
                    for (YcScript script : scriptList) {
                        if (script != null && script.getScriptCode() != null) {
                            scripts.put(script.getScriptCode(), script);
                            if (script.getId() != null) {
                                scriptIds.add(script.getId());
                            }
                        }
                    }
                    if (!scriptIds.isEmpty()) {
                        List<YcScriptVersion> versions = scriptVersionMapper.selectList(
                                new LambdaQueryWrapper<YcScriptVersion>()
                                        .in(YcScriptVersion::getScriptId, scriptIds));
                        if (versions != null) {
                            for (YcScriptVersion version : versions) {
                                if (version != null && version.getScriptId() != null
                                        && version.getVersionNo() != null) {
                                    scriptVersions.put(version.getScriptId() + "@"
                                            + version.getVersionNo(), version);
                                }
                            }
                        }
                    }
                }
            } catch (RuntimeException failure) {
                log.debug("Preload scripts failed, fallback to per-node check", failure);
            }
        }

        return new ValidationPreload(scripts, scriptVersions);
    }

    private void collectReferences(NodeDefinition node, Set<String> scriptCodes, Set<String> visited) {
        if (node == null || !visited.add(node.id())) {
            return;
        }
        if (node.type() == NodeType.SCRIPT && node.scriptRef() != null) {
            String scriptCode = StringUtils.trimToNull(node.scriptRef().scriptCode());
            if (scriptCode != null) {
                scriptCodes.add(scriptCode);
            }
        }
        for (NodeDefinition child : node.children()) {
            collectReferences(child, scriptCodes, visited);
        }
        collectReferences(node.body(), scriptCodes, visited);
        collectReferences(node.condition(), scriptCodes, visited);
        collectReferences(node.thenBranch(), scriptCodes, visited);
        collectReferences(node.elseBranch(), scriptCodes, visited);
        for (NodeDefinition child : node.cases().values()) {
            collectReferences(child, scriptCodes, visited);
        }
        collectReferences(node.defaultCase(), scriptCodes, visited);
        collectReferences(node.catchBody(), scriptCodes, visited);
        collectReferences(node.finallyBody(), scriptCodes, visited);
    }

    private ComponentDescriptor findDescriptor(String code) {
        try {
            for (ComponentDescriptor descriptor : componentRegistry.descriptors()) {
                if (descriptor != null && code.equals(descriptor.code())) {
                    return descriptor;
                }
            }
        } catch (RuntimeException failure) {
            log.debug("Unable to inspect component contract for {}", code, failure);
        }
        return null;
    }

    private YcScript selectScript(String code) {
        LambdaQueryWrapper<YcScript> query = new LambdaQueryWrapper<YcScript>()
                .eq(YcScript::getScriptCode, code)
                .eq(YcScript::getDelFlag, DEL_NORMAL)
                .last("LIMIT 1");
        return scriptMapper.selectOne(query);
    }

    private record ValidationPreload(
            Map<String, YcScript> scripts,
            Map<String, YcScriptVersion> scriptVersions) {
    }

    private static Integer parseVersion(String value) {
        try {
            int number = Integer.parseInt(value);
            return number > 0 ? number : null;
        } catch (NumberFormatException failure) {
            return null;
        }
    }

    private static String text(Object value) {
        return value instanceof String string && !string.isBlank() ? string.trim() : null;
    }
}
