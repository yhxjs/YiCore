/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.execute;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.budget.ExecutionBudget;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompiledNode;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.context.ContextSnapshot;
import com.yicore.runtime.context.DefaultExecutionContext;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.trace.TraceSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.yicore.runtime.execute.InvocationTestSupport.compile;
import static com.yicore.runtime.execute.InvocationTestSupport.compiler;
import static com.yicore.runtime.execute.InvocationTestSupport.document;
import static com.yicore.runtime.execute.InvocationTestSupport.scriptNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InvocationMappingSupportTest {

    @Test
    void resolvesNestedInvocationInputFromTheParentContext() {
        Fixture fixture = fixture(
                Map.of("customer", "input.customer", "input.customer", "input.customer"),
                Map.of(),
                Map.of("customer", Map.of("id", 7))
        );

        assertEquals(
                Map.of("customer", Map.of("id", 7), "input", Map.of("customer", Map.of("id", 7))),
                InvocationMappingSupport.resolveInput(fixture.node(), fixture.context())
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"result", "output", "result.total", "output.total"})
    void scriptOutputNamesAreRelativeFields(String field) {
        Fixture fixture = fixture(Map.of(), Map.of(field, "output.selected"), Map.of());
        Map<String, Object> output = field.contains(".")
                ? Map.of(field.split("\\.")[0], Map.of("total", 7)) : Map.of(field, 7);

        InvocationMappingSupport.applyOutput(fixture.node(), output, fixture.context(),
                ErrorCodes.RUNTIME_INTERNAL, ErrorCategory.INTERNAL, "Invalid output mapping");

        assertEquals(7, fixture.context().context().get("output.selected"));
    }

    @Test
    void overlappingOutputTargetsLeaveTheParentContextUnchanged() {
        Map<String, String> outputMap = new LinkedHashMap<>();
        outputMap.put("profile", "output.profile");
        outputMap.put("profile.id", "output.profile.id");
        Fixture fixture = fixture(Map.of(), outputMap, Map.of());
        fixture.context().context().set("output.existing", "stable");
        ContextSnapshot before = fixture.context().context().snapshot();

        assertThrows(RuntimeFailure.class, () -> InvocationMappingSupport.applyOutput(
                fixture.node(),
                Map.of("profile", Map.of("id", 7)),
                fixture.context(),
                ErrorCodes.RUNTIME_INTERNAL,
                ErrorCategory.INTERNAL,
                "Internal runtime failure"
        ));

        assertEquals(before.values(), fixture.context().context().snapshot().values());
    }

    private static Fixture fixture(
            Map<String, String> inputMap,
            Map<String, String> outputMap,
            Map<String, Object> input
    ) {
        MutableComponentRegistry components = InvocationTestSupport.registry();
        DefaultRuntimeCompiler compiler = compiler(components, (code, version) -> null);
        CompiledChain chain = compile(compiler, document(
                "mapping-chain", "1", scriptNode("script", inputMap, outputMap, null)));
        CancellationSource cancellation = new CancellationSource();
        ExecutionOptions options = new ExecutionOptions(
                null,
                TraceSink.noop(), cancellation, InvocationTestSupport.options().clock(), null, null);
        ExecutionBudget budget = new ExecutionBudget(chain.limits());
        DefaultExecutionContext executionContext = new DefaultExecutionContext(
                input,
                Map.of(),
                Map.of(
                        "executionId", InvocationTestSupport.EXECUTION_ID,
                        "chainCode", chain.code(),
                        "chainVersion", chain.version(),
                        "startedAt", InvocationTestSupport.NOW.toString()
                )
        );
        NodeExecutionContext context = new NodeExecutionContext(
                InvocationTestSupport.EXECUTION_ID,
                chain,
                executionContext,
                budget,
                budget.rootPath(),
                options,
                TraceSink.noop(),
                components,
                null,
                cancellation.token(),
                Deadline.after(Duration.ofMillis(chain.limits().timeoutMs()), options.clock())
        );
        return new Fixture(chain.root(), context);
    }

    private record Fixture(CompiledNode node, NodeExecutionContext context) {
    }
}
