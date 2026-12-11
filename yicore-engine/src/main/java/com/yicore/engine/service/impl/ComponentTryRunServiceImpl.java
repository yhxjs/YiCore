/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.yicore.engine.domain.dto.YcComponentTryRunRequest;
import com.yicore.engine.domain.vo.YcComponentTryRunResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.runtime.normalize.ActionTriggerConfig;
import com.yicore.engine.runtime.normalize.ComponentNodeNormalizer;
import com.yicore.engine.runtime.normalize.ComponentNormalizationException;
import com.yicore.engine.runtime.normalize.NormalizedComponentNode;
import com.yicore.engine.runtime.normalize.RuntimeNodeFactory;
import com.yicore.engine.service.ComponentTryRunService;
import com.yicore.engine.util.PayloadSanitizeUtil;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.execute.ChainRuntime;
import com.yicore.runtime.execute.ExecutionOptions;
import com.yicore.runtime.execute.ExecutionResult;
import com.yicore.runtime.execute.ExecutionStatus;
import com.yicore.runtime.ir.ChainDefinition;
import com.yicore.runtime.ir.NodeDefinition;
import com.yicore.runtime.value.PlainJsonValues;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@ConditionalOnProperty(
        prefix = "yicore.runtime",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@RequiredArgsConstructor
public class ComponentTryRunServiceImpl implements ComponentTryRunService {

    private static final int ERROR_MESSAGE_MAX_BYTES = 2_000;
    private static final String CHAIN_CODE = "component-try-run";
    private static final String CHAIN_VERSION = "1";
    private static final String NODE_ID = "try-component";
    private static final Set<String> ALLOWLIST = Set.of(
            "varAssign", "actionTrigger", "conditionJudge");

    private final MutableComponentRegistry componentRegistry;
    private final ComponentNodeNormalizer normalizer;
    private final RuntimeNodeFactory nodeFactory;
    private final ChainRuntime chainRuntime;
    private final com.yicore.engine.security.ResourceAccessService resourceAccess;

    @Override
    public YcComponentTryRunResultVO tryRun(YcComponentTryRunRequest request) {
        String componentCode = componentCode(request);
        Map<String, Object> rawConfig = configObject(request.getCmpData());
        Map<String, Object> contextBefore = contextObject(request.getMockContext());

        NormalizedComponentNode normalized;
        try {
            normalized = normalizer.normalize(NODE_ID, componentCode, rawConfig);
        } catch (ComponentNormalizationException failure) {
            return failedBeforeExecution(
                    contextBefore,
                    ErrorCodes.COMPONENT_FAILED,
                    "Invalid component configuration: " + failure.field()
            );
        }

        resourceAccess.requireComponent(componentCode, rawConfig);
        NodeDefinition component = nodeFactory.component(normalized, outputOverride(normalized));
        NodeDefinition root = nodeFactory.executionRoot(normalized, component);
        ChainDefinition definition = new ChainDefinition(
                CHAIN_CODE, "Component try run", CHAIN_VERSION, root, List.of());

        CompiledChain compiled;
        try {
            compiled = chainRuntime.compile(definition);
        } catch (CompileException failure) {
            return failedBeforeExecution(contextBefore, failure.code(), failure.getMessage());
        }

        ExecutionResult execution = chainRuntime.execute(
                compiled, contextBefore, ExecutionOptions.defaults());
        Map<String, Object> contextAfter = new LinkedHashMap<>(contextBefore);
        contextAfter.putAll(execution.output());
        if (execution.status() == ExecutionStatus.SUCCEEDED) {
            return result(true, execution.durationMs(), "试跑成功", null, contextBefore, contextAfter);
        }
        ExecutionError error = execution.error();
        String code = error == null ? ErrorCodes.RUNTIME_INTERNAL : error.code();
        String message = error == null ? "Runtime execution failed" : error.message();
        return result(
                false,
                execution.durationMs(),
                "试跑失败",
                formatError(code, message),
                contextBefore,
                contextAfter
        );
    }

    private String componentCode(YcComponentTryRunRequest request) {
        if (request == null || StringUtils.isBlank(request.getComponentId())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "componentId 不能为空");
        }
        String code = request.getComponentId().trim();
        if (componentRegistry.find(code).isEmpty()) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "组件未注册: " + code);
        }
        if (!ALLOWLIST.contains(code)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "不支持试跑的组件: " + code);
        }
        return code;
    }

    private static Map<String, Object> configObject(Object raw) {
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        return plainObject(raw, "cmpData 必须是 plain JSON object");
    }

    private static Map<String, Object> contextObject(Object raw) {
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        return plainObject(raw, "mockContext 必须是 plain JSON object");
    }

    private static Map<String, Object> plainObject(Object raw, String errorMessage) {
        if (!(raw instanceof Map<?, ?>)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, errorMessage);
        }
        try {
            Object copy = PlainJsonValues.mutableCopy(raw);
            if (!(copy instanceof Map<?, ?> map)) {
                throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, errorMessage);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            return typed;
        } catch (IllegalArgumentException failure) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, errorMessage);
        }
    }

    private static Map<String, String> outputOverride(NormalizedComponentNode normalized) {
        Map<String, Object> config = normalized.canonicalConfig();
        return switch (normalized.componentCode()) {
            case "varAssign" -> output(String.valueOf(config.get("targetVar")));
            case "actionTrigger" -> {
                ActionTriggerConfig action = (ActionTriggerConfig) normalized.typedConfig();
                yield action.voidReturn() ? Map.of() : output(optionalOutputVariable(config));
            }
            case "conditionJudge" -> output("result");
            default -> Map.of();
        };
    }

    private static String optionalOutputVariable(Map<String, Object> config) {
        Object value = config.get("outputVar");
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private static Map<String, String> output(String variable) {
        return variable == null ? Map.of() : Map.of("value", "output." + variable);
    }

    private static YcComponentTryRunResultVO failedBeforeExecution(
            Map<String, Object> contextBefore,
            String code,
            String message
    ) {
        return result(
                false, 0, "试跑失败", formatError(code, message),
                contextBefore, contextBefore);
    }

    private static YcComponentTryRunResultVO result(
            boolean success,
            long durationMs,
            String message,
            String errorMessage,
            Map<String, Object> contextBefore,
            Map<String, Object> contextAfter
    ) {
        YcComponentTryRunResultVO result = new YcComponentTryRunResultVO();
        result.setSuccess(success);
        result.setDurationMs(durationMs);
        result.setMessage(message);
        result.setErrorMsg(errorMessage);
        result.setContextBefore(PlainJsonValues.mutableMapCopy(contextBefore));
        result.setContextAfter(PlainJsonValues.mutableMapCopy(contextAfter));
        return result;
    }

    private static String formatError(String code, String message) {
        String safeMessage = PayloadSanitizeUtil.sanitizeAndTruncate(
                StringUtils.defaultIfBlank(message, "Unknown failure"),
                ERROR_MESSAGE_MAX_BYTES
        );
        return code + ": " + safeMessage;
    }
}
