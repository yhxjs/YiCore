/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.component.ComponentArtifactRepository;
import com.yicore.engine.dataaccess.DataOperationRepository;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.runtime.compile.*;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.contract.FieldSchema;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.*;
import com.yicore.runtime.trace.TraceEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Local repeatable capacity sample, not a production SLA or an old/new performance comparison. */
@EnabledIfSystemProperty(named = "yicore.flow.capacity", matches = "true")
class FlowCapacityTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MutableComponentRegistry registry = registry();
    private final Map<String, IrDocument> implementations = new HashMap<>();
    private final Map<String, Object> scalar = object(Map.of("value", Map.of("type", "string")));
    private final DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(registry, new ChainDefinitionResolver() {
        @Override public ComponentDefinition resolveComponent(String code, String version) {
            var doc = implementations.get(code);
            return doc == null ? null : new ComponentDefinition(new ComponentInvocation(code, version, new FieldSchema(scalar), new FieldSchema(scalar)), doc);
        }
    });
    private final FlowDocumentCompiler flows = new FlowDocumentCompiler(json, mock(ComponentArtifactRepository.class), mock(ResourceAccessService.class), compiler, mock(DataOperationRepository.class));
    private final TreeChainRuntime runtime = new TreeChainRuntime(compiler, registry);
    private record Scenario(String name, int nodes, int records, int concurrency, int depth, int payloadBytes) { }

    @Test void recordsNodeBatchConcurrencyDepthAndPayloadCapacityWithTraceCollection() throws Exception {
        var scenarios = List.of(new Scenario("nodes-30", 30, 0, 1, 0, 0), new Scenario("nodes-200", 200, 0, 1, 0, 0),
                new Scenario("records-100", 3, 100, 1, 0, 0), new Scenario("records-1000", 3, 1000, 1, 0, 0),
                new Scenario("concurrency-10", 30, 0, 10, 0, 0), new Scenario("concurrency-50", 30, 0, 50, 0, 0),
                new Scenario("depth-3", 3, 0, 1, 3, 0), new Scenario("depth-8", 3, 0, 1, 8, 0),
                new Scenario("payload-256KiB", 2, 0, 1, 0, 256 * 1024), new Scenario("payload-2MiB", 2, 0, 1, 0, 2 * 1024 * 1024));
        var results = new ArrayList<Map<String, Object>>();
        for (var scenario : scenarios) results.add(measure(scenario));
        var report = new LinkedHashMap<String, Object>();
        report.put("timestamp", java.time.Instant.now().toString()); report.put("jdk", System.getProperty("java.runtime.version"));
        report.put("os", System.getProperty("os.name") + " " + System.getProperty("os.arch")); report.put("processors", Runtime.getRuntime().availableProcessors());
        report.put("cpu", Objects.requireNonNullElse(System.getenv("PROCESSOR_IDENTIFIER"), "not supplied"));
        report.put("maxHeapBytes", Runtime.getRuntime().maxMemory()); report.put("warmupPerScenario", 30); report.put("samplesPerScenario", 200);
        report.put("scope", "Precompiled runtime with in-memory business processing and trace collection. One dimension at a time; excludes API/auth, persistence and external I/O. Heap peaks are JVM-wide, not retained object sizes. No before-change baseline exists.");
        report.put("scenarios", results);
        Path output = Path.of("../.tmp/visual-engine-implementation/flow-capacity.json"); Files.createDirectories(output.getParent());
        Files.writeString(output, json.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    }
    private Map<String, Object> measure(Scenario scenario) throws Exception {
        IrDocument document = scenario.records() > 0 ? batch(scenario.records()) : sequence(scenario.nodes());
        Map<String, Object> input = scenario.records() > 0 ? Map.of("rows", Collections.nCopies(scenario.records(), Map.of("value", " Ada ")))
                : Map.of("value", scenario.payloadBytes() > 0 ? "x".repeat(scenario.payloadBytes()) : " Ada ");
        for (int i = 0; i < scenario.depth(); i++) {
            String code = "layer" + i; implementations.put(code, document);
            var ref = json.convertValue(Map.of("id", "call" + i, "type", "COMPONENT_REF", "componentRef", Map.of("code", code, "version", "1"), "inputMap", Map.of("value", "input.value"), "outputMap", Map.of("value", "output.value")), NodeDefinition.class);
            document = new IrDocument("1.1", new ChainDefinition("parent" + i, "Parent", "1", ref, List.of()), ExecutionLimits.defaults(), UiMetadata.empty());
        }
        var chain = compiler.compile(document);
        for (int i = 0; i < 30; i++) execute(chain, input, scenario, null);
        var events = new ArrayList<TraceEvent>(); execute(chain, input, scenario, events);
        long traceBytes = json.writeValueAsBytes(events.stream().map(e -> Map.of("type", e.type().name(), "details", e.details())).toList()).length;
        var timings = new ConcurrentLinkedQueue<Double>(); var heap = ManagementFactory.getMemoryMXBean(); long heapBefore = heap.getHeapMemoryUsage().getUsed();
        var peak = new AtomicLong(heapBefore); long gcBefore = gcMillis();
        long started = System.nanoTime();
        try (var executor = Executors.newFixedThreadPool(scenario.concurrency())) {
            var gate = new CountDownLatch(1); var pending = new ArrayList<Future<?>>();
            for (int worker = 0; worker < scenario.concurrency(); worker++) {
                final int number = worker;
                pending.add(executor.submit(() -> {
                    gate.await();
                    for (int i = number; i < 200; i += scenario.concurrency()) {
                        long sample = System.nanoTime(); execute(chain, input, scenario, null);
                        timings.add((System.nanoTime() - sample) / 1_000_000.0);
                        peak.accumulateAndGet(heap.getHeapMemoryUsage().getUsed(), Math::max);
                    }
                    return null;
                }));
            }
            gate.countDown(); for (var task : pending) task.get(60, TimeUnit.SECONDS);
        }
        double seconds = (System.nanoTime() - started) / 1_000_000_000.0;
        var sorted = new ArrayList<>(timings); Collections.sort(sorted); assertEquals(200, sorted.size());
        var row = new LinkedHashMap<String, Object>(); row.put("scenario", scenario); row.put("p50Ms", sorted.get(99)); row.put("p95Ms", sorted.get(189)); row.put("p99Ms", sorted.get(197));
        row.put("requestsPerSecond", 200 / seconds); row.put("heapBeforeBytes", heapBefore); row.put("observedPeakHeapBytes", peak.get()); row.put("gcMillis", gcMillis() - gcBefore);
        row.put("traceEventsPerExecution", events.size()); row.put("traceTypeAndDetailsJsonBytes", traceBytes); row.put("failures", 0); return row;
    }
    private void execute(CompiledChain chain, Map<String, Object> input, Scenario scenario, List<TraceEvent> retained) {
        var events = retained == null ? new ArrayList<TraceEvent>() : retained;
        var defaults = ExecutionOptions.defaults();
        var options = new ExecutionOptions(null, events::add, defaults.cancellationSource(), defaults.clock(), null, null);
        var result = runtime.execute(chain, input, options);
        assertEquals(ExecutionStatus.SUCCEEDED, result.status(), String.valueOf(result.error()));
        if (scenario.records() > 0) { var rows = (List<?>) result.output().get("items"); assertEquals(scenario.records(), rows.size()); assertEquals(Map.of("value", "Ada"), rows.getLast()); }
        else assertEquals(scenario.payloadBytes() > 0 ? input.get("value") : "Ada", result.output().get("value"));
        assertFalse(events.isEmpty());
    }
    private IrDocument sequence(int count) {
        var nodes = new ArrayList<Map<String, Object>>(); nodes.add(Map.of("id", "start", "kind", "START"));
        Map<String, Object> source = Map.of("kind", "INPUT", "path", List.of("value"));
        for (int i = 0; i < count - 2; i++) {
            String id = "map" + i;
            var binding = new LinkedHashMap<>(source); binding.put("steps", List.of(Map.of("function", "TRIM", "version", 1)));
            nodes.add(Map.of("id", id, "kind", "MAP", "outputSchema", scalar, "inputs", Map.of("value", binding)));
            source = Map.of("kind", "NODE", "nodeId", id, "path", List.of("value"));
        }
        nodes.add(Map.of("id", "end", "kind", "END", "inputs", Map.of("value", source)));
        return compileDocument(nodes, scalar, scalar);
    }
    private IrDocument batch(int count) {
        var list = json.convertValue(Map.of("id", "batch", "type", "COMPONENT", "component", "listProcess", "config", Map.of(
                "source", Map.of("kind", "REFERENCE", "path", "input.rows"), "schema", scalar, "maxItems", count, "failurePolicy", "FAIL",
                "bindings", Map.of("value", Map.of("kind", "REFERENCE", "path", "vars.item.value", "steps", List.of(Map.of("function", "TRIM", "version", 1))))), "outputMap", Map.of("value", "vars.batch")), NodeDefinition.class);
        var output = json.convertValue(Map.of("id", "result", "type", "COMPONENT", "component", "flowOutput", "config", Map.of(
                "schema", object(Map.of("items", Map.of("type", "array", "items", scalar))), "bindings", Map.of("items", Map.of("kind", "REFERENCE", "path", "vars.batch.items")))), NodeDefinition.class);
        var root = json.convertValue(Map.of("id", "root", "type", "THEN", "children", List.of(list, output)), NodeDefinition.class);
        return new IrDocument("1.1", new ChainDefinition("capacity", "Capacity", "1", root, List.of(new VariableDefinition("vars.batch", "json", VariableDirection.LOCAL, false, Map.of(), MergePolicy.REJECT, null, null))), ExecutionLimits.defaults(), UiMetadata.empty());
    }
    private IrDocument compileDocument(List<? extends Map<String, Object>> nodes, Map<String, Object> input, Map<String, Object> output) {
        var edges = new ArrayList<Map<String, Object>>();
        for (int i = 1; i < nodes.size(); i++) edges.add(Map.of("id", "e" + i, "source", nodes.get(i - 1).get("id"), "target", nodes.get(i).get("id")));
        var doc = json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", input, "outputSchema", output, "nodes", nodes, "edges", edges), FlowDocument.class);
        return flows.compile(doc, "capacity", "Capacity", 1).ir();
    }
    private long gcMillis() { return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> Math.max(0, b.getCollectionTime())).sum(); }
    private static Map<String, Object> object(Map<String, Object> fields) { return Map.of("type", "object", "properties", fields, "required", new ArrayList<>(fields.keySet())); }
    private MutableComponentRegistry registry() { var result = new MutableComponentRegistry(); var bindings = new FieldBindingComponent(); result.register(bindings); result.register(new FlowOutputComponent(bindings)); result.register(new CollectionProcessingComponent(json)); return result; }
}
