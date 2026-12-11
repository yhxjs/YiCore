/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.config;

import com.yicore.runtime.compile.ChainDefinitionResolver;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.VoidResult;
import com.yicore.runtime.condition.ConditionEvaluator;
import com.yicore.runtime.execute.TreeChainRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeComponentConfigurationTest {

    private static final ComponentContract CONTRACT =
            new ComponentContract(Set.of(), Set.of(), Map.of());
    private static final ChainDefinitionResolver DATABASE_RESOLVER =
            (chainCode, version) -> null;

    @Test
    void registersEachBuiltInExactlyOnceAndSortsDescriptorsByCode() {
        try (AnnotationConfigApplicationContext context = start(builtIns())) {
            MutableComponentRegistry registry = context.getBean(MutableComponentRegistry.class);

            assertThat(registry.descriptors()).extracting(descriptor -> descriptor.code())
                    .containsExactly(
                            "actionTrigger",
                            "conditionJudge",
                            "varAssign"
                    );
            assertThat(registry.descriptors()).extracting(descriptor -> descriptor.code())
                    .doesNotHaveDuplicates();
        }
    }

    @Test
    void refusesToStartWhenAnyBuiltInIsMissing() {
        List<RuntimeComponent> components = new ArrayList<>(builtIns());
        components.removeIf(component -> component.code().equals("varAssign"));

        assertStartupFails(components);
    }

    @Test
    void refusesToStartWhenAnyBuiltInIsDuplicated() {
        List<RuntimeComponent> components = new ArrayList<>(builtIns());
        components.add(component("actionTrigger", ComponentKind.ACTION, CONTRACT));

        assertStartupFails(components);
    }

    @Test
    void refusesToStartForBlankOrMalformedExtensionCode() {
        assertStartupFails(withExtension(component(" ", ComponentKind.ACTION, CONTRACT)));
        assertStartupFails(withExtension(component("invalid.code", ComponentKind.ACTION, CONTRACT)));
    }

    @Test
    void refusesToStartForNullKindOrContract() {
        assertStartupFails(withExtension(component("nullKind", null, CONTRACT)));
        assertStartupFails(withExtension(component("nullContract", ComponentKind.ACTION, null)));
    }

    @Test
    void registersAdditionalValidExtension() {
        try (AnnotationConfigApplicationContext context = start(
                withExtension(component("customSwitch", ComponentKind.SWITCH, CONTRACT)))) {
            assertThat(context.getBean(MutableComponentRegistry.class).descriptors())
                    .extracting(descriptor -> descriptor.code())
                    .containsExactly(
                            "actionTrigger",
                            "conditionJudge",
                            "customSwitch",
                            "varAssign"
                    );
        }
    }

    @Test
    void exposesSingletonRegistryCompilerRuntimeAndConditionEvaluator() throws Exception {
        try (AnnotationConfigApplicationContext context = start(builtIns())) {
            MutableComponentRegistry registry = context.getBean(MutableComponentRegistry.class);
            RuntimeCompiler compiler = context.getBean(RuntimeCompiler.class);
            TreeChainRuntime runtime = context.getBean(TreeChainRuntime.class);

            assertThat(context.getBeansOfType(MutableComponentRegistry.class)).hasSize(1);
            assertThat(context.getBean(MutableComponentRegistry.class)).isSameAs(registry);
            assertThat(compiler).isInstanceOf(DefaultRuntimeCompiler.class);
            assertThat(field(compiler, "components")).isSameAs(registry);
            assertThat(field(runtime, "compiler")).isSameAs(compiler);
            assertThat(field(runtime, "components")).isSameAs(registry);
            assertThat(context.getBean(ConditionEvaluator.class)).isNotNull();

            ChainDefinitionResolver resolver = (ChainDefinitionResolver) field(compiler, "resolver");
            assertThat(resolver).isSameAs(DATABASE_RESOLVER);
        }
    }

    @Test
    void disabledRuntimeKeepsTheCompilerButDoesNotCreateTheExecutionRuntime() {
        try (AnnotationConfigApplicationContext context = context(builtIns())) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "runtime-disabled",
                    Map.of("yicore.runtime.enabled", "false")));
            context.refresh();

            assertThat(context.getBeansOfType(RuntimeCompiler.class)).hasSize(1);
            assertThat(context.getBeansOfType(TreeChainRuntime.class)).isEmpty();
        }
    }

    @Test
    void refusesToStartWithoutTheDatabaseChainDefinitionResolver() {
        try (AnnotationConfigApplicationContext context = context(builtIns(), false)) {
            assertThatThrownBy(context::refresh).isInstanceOf(RuntimeException.class);
        }
    }

    private static AnnotationConfigApplicationContext start(List<RuntimeComponent> components) {
        AnnotationConfigApplicationContext context = context(components);
        context.refresh();
        return context;
    }

    private static void assertStartupFails(List<RuntimeComponent> components) {
        try (AnnotationConfigApplicationContext context = context(components)) {
            assertThatThrownBy(context::refresh).isInstanceOf(RuntimeException.class);
        }
    }

    private static AnnotationConfigApplicationContext context(List<RuntimeComponent> components) {
        return context(components, true);
    }

    private static AnnotationConfigApplicationContext context(
            List<RuntimeComponent> components,
            boolean registerResolver
    ) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        for (int index = 0; index < components.size(); index++) {
            RuntimeComponent component = components.get(index);
            context.registerBean("runtimeComponent" + index, RuntimeComponent.class, () -> component);
        }
        if (registerResolver) {
            context.registerBean(ChainDefinitionResolver.class, () -> DATABASE_RESOLVER);
        }
        context.register(RuntimeComponentConfiguration.class);
        return context;
    }

    private static List<RuntimeComponent> builtIns() {
        return List.of(
                component("varAssign", ComponentKind.ACTION, CONTRACT),
                component("conditionJudge", ComponentKind.CONDITION, CONTRACT),
                component("actionTrigger", ComponentKind.ACTION, CONTRACT)
        );
    }

    private static List<RuntimeComponent> withExtension(RuntimeComponent extension) {
        List<RuntimeComponent> components = new ArrayList<>(builtIns());
        components.add(extension);
        return components;
    }

    private static RuntimeComponent component(
            String code,
            ComponentKind kind,
            ComponentContract contract
    ) {
        return new RuntimeComponent() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public ComponentKind kind() {
                return kind;
            }

            @Override
            public ComponentContract contract() {
                return contract;
            }

            @Override
            public ComponentResult execute(ComponentRequest request) {
                return VoidResult.INSTANCE;
            }
        };
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
