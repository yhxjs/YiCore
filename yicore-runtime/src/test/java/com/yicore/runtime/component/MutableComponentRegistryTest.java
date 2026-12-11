/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import com.yicore.runtime.budget.CancellationSource;
import com.yicore.runtime.budget.Deadline;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.context.MutableContext;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;
import com.yicore.runtime.trace.NodeDataCapture;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MutableComponentRegistryTest {

    @Test
    void exposesExactComponentKindsAndTypedResults() {
        assertEquals(List.of(
                ComponentKind.ACTION,
                ComponentKind.CONDITION,
                ComponentKind.SWITCH,
                ComponentKind.ITERATOR_SOURCE
        ), List.of(ComponentKind.values()));

        assertEquals(true, new BooleanResult(true).value());
        assertEquals("premium", new SwitchResult("premium").value());
        assertSame(VoidResult.INSTANCE, VoidResult.INSTANCE);
        assertInstanceOf(ComponentResult.class, new ValueResult("value"));
        assertInstanceOf(ComponentResult.class, new BooleanResult(false));
        assertInstanceOf(ComponentResult.class, new SwitchResult("default"));
        assertInstanceOf(ComponentResult.class, VoidResult.INSTANCE);
    }

    @Test
    void valueResultOwnsPlainJsonValueAndRejectsUnsafeValues() {
        List<Object> nested = new ArrayList<>(List.of("original"));
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("nested", nested);

        ValueResult result = new ValueResult(value);
        nested.set(0, "changed");
        value.put("late", true);

        assertEquals(Map.of("nested", List.of("original")), result.value());
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<String, Object>) result.value()).put("x", true));
        assertThrows(IllegalArgumentException.class, () -> new ValueResult(Set.of("unsafe")));
        assertThrows(IllegalArgumentException.class, () -> new ValueResult(Double.NaN));
    }

    @Test
    void componentContractOwnsSortedPathsAndPlainJsonSchema() {
        Set<String> readPaths = new LinkedHashSet<>(List.of("vars.z", "input.a"));
        Set<String> writePaths = new LinkedHashSet<>(List.of("output.z", "vars.a"));
        List<Object> types = new ArrayList<>(List.of("string"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("types", types);

        ComponentContract contract = new ComponentContract(readPaths, writePaths, schema);
        readPaths.clear();
        writePaths.clear();
        types.set(0, "changed");
        schema.put("late", true);

        assertEquals(List.of("input.a", "vars.z"), List.copyOf(contract.readPaths()));
        assertEquals(List.of("output.z", "vars.a"), List.copyOf(contract.writePaths()));
        assertEquals(Map.of("types", List.of("string")), contract.configSchema());
        assertThrows(UnsupportedOperationException.class, () -> contract.readPaths().add("input.x"));
        assertThrows(UnsupportedOperationException.class, () -> contract.configSchema().put("x", true));
        assertThrows(IllegalArgumentException.class,
                () -> new ComponentContract(Set.of(" "), Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ComponentContract(Set.of(), Set.of(), Map.of("unsafe", Set.of("x"))));
    }

    @Test
    void componentRequestExposesExactRuntimeInputsAndOwnsConfig() {
        MutableContext context = new TestContext();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("headers", new ArrayList<>(List.of("original")));
        CancellationSource cancellation = new CancellationSource();
        Deadline deadline = Deadline.unlimited(Clock.systemUTC());

        ComponentRequest request = new ComponentRequest(
                "node-1",
                context,
                context,
                config,
                cancellation.token(),
                deadline,
                "execution-1",
                2
        , new ExecutionResources(), NodeDataCapture.disabled());
        ((List<Object>) config.get("headers")).set(0, "changed");

        assertEquals("node-1", request.nodeId());
        assertSame(context, request.input());
        assertSame(context, request.vars());
        assertEquals(Map.of("headers", List.of("original")), request.config());
        assertSame(cancellation.token(), request.cancellation());
        assertSame(deadline, request.deadline());
        assertEquals("execution-1", request.executionId());
        assertEquals(2, request.attempt());
        assertThrows(UnsupportedOperationException.class, () -> request.config().put("x", true));
        assertThrows(IllegalArgumentException.class,
                () -> new ComponentRequest("node", context, context, Map.of(), cancellation.token(), deadline,
                        "execution", 0, new ExecutionResources(), NodeDataCapture.disabled()));
        assertThrows(IllegalArgumentException.class,
                () -> new ComponentRequest("node", context, context, Map.of("unsafe", new Object()),
                        cancellation.token(), deadline, "execution", 1, new ExecutionResources(), NodeDataCapture.disabled()));
    }

    @Test
    void registersFindsAndRequiresComponents() {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        RuntimeComponent component = component("payment", ComponentKind.ACTION);

        registry.register(component);

        assertSame(component, registry.find("payment").orElseThrow());
        assertSame(component, registry.require("payment"));
        assertTrue(registry.find("missing").isEmpty());
    }

    @Test
    void entrySnapshotsAtomicallyPairCapturedComponentAndDescriptor() {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        RuntimeComponent component = component("payment", ComponentKind.ACTION);
        registry.register(component);

        ComponentRegistry.EntrySnapshot entry = registry.entriesSnapshot().iterator().next();

        assertSame(component, entry.component());
        assertEquals("payment", entry.descriptor().code());
        assertEquals(ComponentKind.ACTION, entry.descriptor().kind());
        assertThrows(UnsupportedOperationException.class, registry.entriesSnapshot()::clear);
    }

    @Test
    void rejectsBlankAndDuplicateCodesWithStableCompileError() {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        RuntimeComponent payment = component("payment", ComponentKind.ACTION);
        registry.register(payment);

        CompileException duplicate = assertThrows(CompileException.class,
                () -> registry.register(component("payment", ComponentKind.CONDITION)));
        CompileException blank = assertThrows(CompileException.class,
                () -> registry.register(component("  ", ComponentKind.ACTION)));

        assertEquals(ErrorCodes.COMPILE_COMPONENT_DUPLICATE, duplicate.code());
        assertEquals(ErrorCodes.COMPILE_COMPONENT_DUPLICATE, blank.code());
        assertSame(payment, registry.require("payment"));
    }

    @Test
    void missingRequireUsesStableComponentError() {
        MutableComponentRegistry registry = new MutableComponentRegistry();

        RuntimeFailure failure = assertThrows(RuntimeFailure.class, () -> registry.require("missing"));

        assertEquals(ErrorCodes.COMPONENT_NOT_FOUND, failure.code());
        assertTrue(failure.getMessage().contains("missing"));
        assertTrue(registry.find(" ").isEmpty());
    }

    @Test
    void descriptorsAreImmutableSnapshotsSortedByCode() {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        registry.register(component("zeta", ComponentKind.SWITCH));
        var before = registry.descriptors();
        registry.register(component("alpha", ComponentKind.CONDITION));
        var after = registry.descriptors();

        assertEquals(List.of("zeta"), before.stream().map(ComponentDescriptor::code).toList());
        assertEquals(List.of("alpha", "zeta"), after.stream().map(ComponentDescriptor::code).toList());
        assertEquals(ComponentKind.CONDITION, after.iterator().next().kind());
        assertThrows(UnsupportedOperationException.class, after::clear);
    }

    @Test
    void registrationCapturesMetadataOnceAndDescriptorsStayConsistent() {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        MutableMetadataComponent component = new MutableMetadataComponent(
                "alpha",
                ComponentKind.ACTION,
                contract("input.original", "output.original")
        );

        registry.register(component);
        component.setMetadata(
                "beta",
                ComponentKind.SWITCH,
                contract("input.changed", "output.changed")
        );

        ComponentDescriptor descriptor = registry.descriptors().iterator().next();
        assertEquals("alpha", descriptor.code());
        assertEquals(ComponentKind.ACTION, descriptor.kind());
        assertEquals(Set.of("input.original"), descriptor.contract().readPaths());
        assertSame(component, registry.find("alpha").orElseThrow());
        assertTrue(registry.find("beta").isEmpty());
        assertEquals(1, component.codeCalls());
        assertEquals(1, component.kindCalls());
        assertEquals(1, component.contractCalls());
    }

    @Test
    void rejectsMalformedCodeAndNullMetadataWithControlledCompileError() {
        MutableComponentRegistry registry = new MutableComponentRegistry();

        List<RuntimeComponent> invalidComponents = List.of(
                component("bad code", ComponentKind.ACTION),
                component("bad@code", ComponentKind.ACTION),
                component("bad.code", ComponentKind.ACTION),
                component("-bad", ComponentKind.ACTION),
                new MutableMetadataComponent("null_kind", null, contract("input.value", "output.value")),
                new MutableMetadataComponent("null_contract", ComponentKind.ACTION, null)
        );

        for (RuntimeComponent component : invalidComponents) {
            CompileException failure = assertThrows(CompileException.class, () -> registry.register(component));
            assertEquals(ErrorCodes.COMPILE_COMPONENT_DUPLICATE, failure.code());
        }
        assertTrue(registry.descriptors().isEmpty());
    }

    @Test
    void concurrentRegistrationsPublishCapturedDescriptorsAtomically() throws Exception {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        int count = 64;
        List<MutableMetadataComponent> components = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            components.add(new MutableMetadataComponent(
                    "component_%03d".formatted(index),
                    ComponentKind.ACTION,
                    contract("input.%d".formatted(index), "output.%d".formatted(index))
            ));
        }

        ExecutorService executor = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (MutableMetadataComponent component : components) {
                writers.add(executor.submit(() -> {
                    await(start);
                    registry.register(component);
                    component.setMetadata("mutated_" + component.originalCode(), ComponentKind.SWITCH,
                            contract("input.mutated", "output.mutated"));
                }));
            }
            Future<?> reader = executor.submit(() -> {
                await(start);
                try {
                    while (writers.stream().anyMatch(writer -> !writer.isDone())) {
                        assertCapturedDescriptorSnapshot(registry);
                    }
                    assertCapturedDescriptorSnapshot(registry);
                } catch (Throwable failure) {
                    readerFailure.compareAndSet(null, failure);
                }
            });

            start.countDown();
            for (Future<?> writer : writers) {
                writer.get();
            }
            reader.get();

            if (readerFailure.get() != null) {
                throw new AssertionError(readerFailure.get());
            }
            assertEquals(count, registry.descriptors().size());
            for (MutableMetadataComponent component : components) {
                assertEquals(1, component.codeCalls());
                assertEquals(1, component.kindCalls());
                assertEquals(1, component.contractCalls());
                assertSame(component, registry.require(component.originalCode()));
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentRegistrationsAndReadsExposeOnlyCompleteSortedSnapshots() throws Exception {
        MutableComponentRegistry registry = new MutableComponentRegistry();
        int count = 64;
        ExecutorService executor = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                int componentIndex = index;
                writers.add(executor.submit(() -> {
                    await(start);
                    registry.register(component("component-%03d".formatted(componentIndex), ComponentKind.ACTION));
                }));
            }
            Future<?> reader = executor.submit(() -> {
                await(start);
                while (writers.stream().anyMatch(writer -> !writer.isDone())) {
                    List<String> codes = registry.descriptors().stream().map(ComponentDescriptor::code).toList();
                    assertEquals(codes.stream().sorted().toList(), codes);
                    assertEquals(codes.size(), new LinkedHashSet<>(codes).size());
                    assertFalse(codes.stream().anyMatch(code -> registry.find(code).isEmpty()));
                }
            });

            start.countDown();
            for (Future<?> writer : writers) {
                writer.get();
            }
            reader.get();

            assertEquals(count, registry.descriptors().size());
        } finally {
            executor.shutdownNow();
        }
    }

    private static void assertCapturedDescriptorSnapshot(MutableComponentRegistry registry) {
        List<ComponentDescriptor> descriptors = List.copyOf(registry.descriptors());
        List<String> codes = descriptors.stream().map(ComponentDescriptor::code).toList();
        assertEquals(codes.stream().sorted().toList(), codes);
        assertEquals(codes.size(), new LinkedHashSet<>(codes).size());
        for (ComponentDescriptor descriptor : descriptors) {
            assertTrue(descriptor.code().startsWith("component_"));
            assertEquals(ComponentKind.ACTION, descriptor.kind());
            assertTrue(registry.find(descriptor.code()).isPresent());
        }
    }

    private static ComponentContract contract(String readPath, String writePath) {
        return new ComponentContract(Set.of(readPath), Set.of(writePath), Map.of("type", "object"));
    }

    private static RuntimeComponent component(String code, ComponentKind kind) {
        ComponentContract contract = new ComponentContract(Set.of("input.value"), Set.of("output.value"),
                Map.of("type", "object"));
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

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private static final class MutableMetadataComponent implements RuntimeComponent {
        private final String originalCode;
        private final AtomicReference<String> code;
        private final AtomicReference<ComponentKind> kind;
        private final AtomicReference<ComponentContract> contract;
        private final AtomicInteger codeCalls = new AtomicInteger();
        private final AtomicInteger kindCalls = new AtomicInteger();
        private final AtomicInteger contractCalls = new AtomicInteger();

        private MutableMetadataComponent(String code, ComponentKind kind, ComponentContract contract) {
            this.originalCode = code;
            this.code = new AtomicReference<>(code);
            this.kind = new AtomicReference<>(kind);
            this.contract = new AtomicReference<>(contract);
        }

        @Override
        public String code() {
            codeCalls.incrementAndGet();
            return code.get();
        }

        @Override
        public ComponentKind kind() {
            kindCalls.incrementAndGet();
            return kind.get();
        }

        @Override
        public ComponentContract contract() {
            contractCalls.incrementAndGet();
            return contract.get();
        }

        @Override
        public ComponentResult execute(ComponentRequest request) {
            return VoidResult.INSTANCE;
        }

        private void setMetadata(String code, ComponentKind kind, ComponentContract contract) {
            this.code.set(code);
            this.kind.set(kind);
            this.contract.set(contract);
        }

        private String originalCode() {
            return originalCode;
        }

        private int codeCalls() {
            return codeCalls.get();
        }

        private int kindCalls() {
            return kindCalls.get();
        }

        private int contractCalls() {
            return contractCalls.get();
        }
    }

    private static final class TestContext implements MutableContext {
        @Override
        public Object get(String path) {
            return null;
        }

        @Override
        public <T> T get(String path, Class<T> type) {
            return null;
        }

        @Override
        public boolean contains(String path) {
            return false;
        }

        @Override
        public void set(String path, Object value) {
        }
    }
}
