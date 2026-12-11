/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.config;

import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.compile.ChainDefinitionResolver;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.condition.ConditionEvaluator;
import com.yicore.runtime.context.ContextMergeStrategy;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import com.yicore.runtime.execute.TreeChainRuntime;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
public class RuntimeComponentConfiguration {

    private static final Set<String> BUILT_IN_CODES = Set.of(
            "varAssign",
            "conditionJudge",
            "actionTrigger"
    );

    @Bean
    public ConditionEvaluator conditionEvaluator() {
        return new ConditionEvaluator();
    }

    @Bean
    public MutableComponentRegistry mutableComponentRegistry(List<RuntimeComponent> components) {
        validateBuiltIns(components);
        MutableComponentRegistry registry = new MutableComponentRegistry();
        components.stream()
                .sorted(Comparator.comparing(
                        RuntimeComponent::code,
                        Comparator.nullsFirst(Comparator.naturalOrder())
                ))
                .forEach(registry::register);
        return registry;
    }

    @Bean
    public ContextMergeStrategyRegistry contextMergeStrategyRegistry(
            java.util.Map<String, ContextMergeStrategy> strategies) {
        return ContextMergeStrategyRegistry.of(strategies);
    }

    @Bean
    public RuntimeCompiler runtimeCompiler(
            MutableComponentRegistry registry,
            ChainDefinitionResolver resolver,
            ContextMergeStrategyRegistry mergeStrategies
    ) {
        return new DefaultRuntimeCompiler(registry, resolver, mergeStrategies);
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "yicore.runtime",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public TreeChainRuntime treeChainRuntime(
            RuntimeCompiler compiler,
            MutableComponentRegistry registry,
            ObjectProvider<com.yicore.runtime.script.ScriptExecutorPort> scripts,
            ContextMergeStrategyRegistry mergeStrategies
    ) {
        return new TreeChainRuntime(
                compiler,
                registry,
                scripts.getIfAvailable(),
                () -> UUID.randomUUID().toString(),
                mergeStrategies);
    }

    private static void validateBuiltIns(List<RuntimeComponent> components) {
        for (String code : BUILT_IN_CODES) {
            long count = components.stream()
                    .filter(component -> code.equals(component.code()))
                    .count();
            if (count != 1) {
                throw new IllegalStateException(
                        "Built-in runtime component '" + code + "' must be registered exactly once");
            }
        }
    }
}
