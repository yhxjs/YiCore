/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.*;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.component.*;
import com.yicore.engine.component.BusinessComponentModels;
import com.yicore.engine.component.BusinessComponentService;
import com.yicore.engine.component.ComponentLifecycleService;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.flow.*;
import com.yicore.engine.mapper.YcExecLogMapper;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.service.YcTraceService;
import com.yicore.engine.trace.DatabaseTraceSink;
import com.yicore.engine.validate.IrPlatformValidationService;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.execute.*;
import com.yicore.runtime.ir.IrCodec;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.yicore.engine.flow.FlowModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfSystemProperty(named = "yicore.mysql.it", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FlowGovernanceMySqlIntegrationTest {
    private static final String URL = System.getProperty("yicore.mysql.url", "jdbc:mysql://127.0.0.1:33309/");
    private static final String USER = System.getProperty("yicore.mysql.user", "root"), PASSWORD = System.getProperty("yicore.mysql.password", "");
    private static final String SCHEMA = "yc_govern_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&createDatabaseIfNotExist=true";
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> URL + SCHEMA + OPTIONS); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("yicore.security.jwt-secret", () -> "governance-integration-secret-01234567890123456789"); r.add("yicore.security.bootstrap-token", () -> "governance-integration-bootstrap-0123456789");
        r.add("yicore.datasource.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("yicore.interaction.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("yicore.runtime.enabled", () -> "false"); r.add("yicore.runtime.worker-jar", () -> Path.of("../yicore-script-worker/target/yicore-script-worker.jar").toAbsolutePath().normalize().toString());
        r.add("yicore.execution.finalization-journal-dir", () -> System.getProperty("java.io.tmpdir") + "/" + SCHEMA);
    }
    @AfterAll static void cleanup() { new JdbcTemplate(new DriverManagerDataSource(URL + OPTIONS, USER, PASSWORD)).execute("DROP DATABASE IF EXISTS " + SCHEMA); }
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired FlowDraftService flows;
    @Autowired FlowRegressionService tests;
    @Autowired FlowExtractionService extraction;
    @Autowired BusinessComponentService components;
    @Autowired ComponentLifecycleService lifecycle;
    @Autowired com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    @Autowired RuntimeCompiler compiler;
    @Autowired MutableComponentRegistry registry;
    @Autowired DatabaseTraceSink traces;
    @Autowired YcTraceService traceService;
    @Autowired YcExecLogMapper logs;
    @Autowired com.yicore.engine.security.ExecutionAdmission admission;
    @Autowired com.yicore.engine.execute.job.AsyncExecutionJobService queue;
    @Autowired com.yicore.engine.execute.job.AsyncExecutionPayloadCodec payloads;
    @Autowired com.yicore.engine.security.ResourceAccessService access;
    @Autowired FlowDeploymentService deploymentService;
    @Autowired com.yicore.engine.trace.BusinessTraceProjection projection;
    @Autowired com.yicore.engine.mapper.YcExecStepMapper steps;
    @MockitoSpyBean FlowDocumentCompiler documentCompiler;
    @MockitoSpyBean FlowSimulation simulation;
    @MockitoSpyBean IrPlatformValidationService validation;
    @Autowired PlatformTransactionManager transactions;
    private long actorId;
    private String username;
    private boolean platformActor;
    private Set<String> actorPermissions;
    @BeforeEach void identity() {
        actorId = cn.hutool.core.util.IdUtil.getSnowflakeNextId(); username = "governance_" + actorId;
        platformActor = true; actorPermissions = Set.of();
        jdbc.update("INSERT INTO yc_user(id, username, password_hash) VALUES (?, ?, 'unused')", actorId, username);
        jdbc.update("INSERT INTO yc_user_role VALUES (?, 1)", actorId);
        jdbc.update("INSERT IGNORE INTO yc_user(id, username, password_hash) VALUES (9982, 'governance-reader', 'unused')");
        jdbc.update("INSERT IGNORE INTO yc_user_role VALUES (9982, 3)");
        SecurityContext.set(actor());
    }
    @AfterEach void clear() { SecurityContext.clear(); }

    @Test void promotesValidatedFlowOnlyBetweenAdjacentEnvironmentsAndAdvancesRegistryRevision() {
        long id = Long.parseLong(flows.create(new SaveRequest("逻辑环境晋级", null, document())));
        var published = publish(id);
        var development = deploymentService.deployments(id).getFirst();
        assertEquals("development", development.code());
        assertEquals(published.version(), development.version());
        String packageHash = development.packageHash();
        assertNotNull(packageHash);
        assertEquals(0, deploymentService.deployments(id).get(1).revision());

        assertEquals(400, assertThrows(BizException.class, () -> deploymentService.promote(id,
                new FlowDeploymentService.PromotionRequest("development", "production", packageHash, 0))).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> deploymentService.promote(id,
                new FlowDeploymentService.PromotionRequest("development", "test", "f".repeat(64), 0))).getCode());

        long beforePromotion = jdbc.queryForObject("SELECT registry_revision FROM yc_chain WHERE id = ?", Long.class, id);
        deploymentService.promote(id, new FlowDeploymentService.PromotionRequest("development", "test", packageHash, 0));
        var test = deploymentService.deployments(id).get(1);
        assertEquals(published.version(), test.version());
        assertEquals(1, test.revision());
        assertEquals(beforePromotion + 1, jdbc.queryForObject("SELECT registry_revision FROM yc_chain WHERE id = ?", Long.class, id));
        assertEquals(409, assertThrows(BizException.class, () -> deploymentService.promote(id,
                new FlowDeploymentService.PromotionRequest("development", "test", packageHash, 0))).getCode());

        deploymentService.promote(id, new FlowDeploymentService.PromotionRequest("test", "production", packageHash, 0));
        assertEquals(published.version(), deploymentService.deployments(id).get(2).version());

        platformActor = false;
        actorPermissions = Set.of();
        SecurityContext.set(actor());
        assertEquals(403, assertThrows(BizException.class, () -> deploymentService.promote(id,
                new FlowDeploymentService.PromotionRequest("test", "production", packageHash, 1))).getCode());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"TO_NUMBER", "TO_INTEGER", "ADD", "ROUND"})
    void numericFixturesSurviveSavingReloadingAndFlowAndComponentPublication(String function) {
        var steps = new ArrayList<Map<String, Object>>();
        steps.add(Map.of("function", "TO_NUMBER", "version", 1));
        if (function.equals("ADD")) steps.add(Map.of("function", function, "version", 1, "operand", Map.of("kind", "CONSTANT", "value", 0)));
        else if (function.equals("ROUND")) steps.add(Map.of("function", function, "version", 1, "digits", 0));
        else if (function.equals("TO_INTEGER")) steps.add(Map.of("function", function, "version", 1));
        var document = numericDocument(steps);
        long id = Long.parseLong(flows.create(new SaveRequest("数值回归", null, document)));
        var draft = flows.get(id);
        var sample = new PreviewRequest(draft.revision(), draft.documentHash(), Map.of("text", "1"), Map.of());
        assertEquals(400, assertThrows(BizException.class, () -> tests.save(id, new FlowRegressionService.Save("不同结果", sample, Map.of("amount", 2)))).getCode());
        tests.save(id, new FlowRegressionService.Save("数值一致", sample, Map.of("amount", 1)));
        assertTrue(tests.run(id, draft.revision(), draft.documentHash()).success());
        var published = publish(id);

        long component = Long.parseLong(components.save(null, new BusinessComponentModels.DraftRequest("numeric_" + function.toLowerCase(Locale.ROOT), "数值组件", "", "", document, null)));
        var rules = components.draft(component).rules();
        tests.save(com.yicore.engine.security.ResourceAccessService.Type.COMPONENT, component,
                new FlowRegressionService.Save("组件数值", new PreviewRequest(rules.revision(), rules.documentHash(), Map.of("text", "1"), Map.of()), Map.of("amount", 1)));
        assertTrue(tests.run(com.yicore.engine.security.ResourceAccessService.Type.COMPONENT, component, rules.revision(), rules.documentHash()).success());
        components.publish(component, new BusinessComponentModels.PublishRequest(rules.revision(), components.validate(component, rules.revision()).compiledHash()));

        steps.add(Map.of("function", "ADD", "version", 1, "operand", Map.of("kind", "CONSTANT", "value", 1)));
        flows.save(id, new SaveRequest(draft.name(), draft.revision(), numericDocument(steps)));
        var changed = flows.get(id);
        assertFalse(tests.run(id, changed.revision(), changed.documentHash()).success());
        var validation = flows.validate(id, changed.revision());
        assertTrue(validation.success());
        assertThrows(BizException.class, () -> flows.publish(id, publication(validation)));
        assertEquals(published.version(), flows.get(id).publishedVersion());
    }

    private FlowDocument numericDocument(List<Map<String, Object>> steps) {
        var input = Map.of("type", "object", "properties", Map.of("text", Map.of("type", "string")), "required", List.of("text"));
        var output = Map.of("type", "object", "properties", Map.of("amount", Map.of("type", "number")), "required", List.of("amount"));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", input, "outputSchema", output,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "end", "kind", "END", "inputs", Map.of("amount", Map.of("kind", "INPUT", "path", List.of("text"), "steps", steps)))),
                "edges", List.of(Map.of("id", "edge", "source", "start", "target", "end"))), FlowDocument.class);
    }

    @Test void encryptedFixturesBlockChangedFlowAndComponentReleasesWithoutMovingThePublishedVersion() {
        long id = Long.parseLong(flows.create(new SaveRequest("有回归的实现", null, document("PRIVATE-OUTPUT", true))));
        var draft = flows.get(id);
        String caseId = tests.save(id, new FlowRegressionService.Save("固定结果", new PreviewRequest(1, draft.documentHash(), Map.of("name", "input-private"), Map.of()), Map.of("name", "PRIVATE-OUTPUT")));
        String encrypted = jdbc.queryForObject("SELECT payload_ciphertext FROM yc_flow_test_case WHERE id = ?", String.class, caseId);
        assertFalse(encrypted.contains("input-private")); assertFalse(encrypted.contains("PRIVATE-OUTPUT"));
        assertTrue(tests.run(id, 1, draft.documentHash()).success()); var published = publish(id);
        flows.save(id, new SaveRequest(draft.name(), 1L, document("CHANGED", true))); var changed = flows.validate(id, 2); assertTrue(changed.success());
        assertFalse(tests.run(id, 2, flows.get(id).documentHash()).success());
        assertThrows(BizException.class, () -> flows.publish(id, publication(changed)));
        assertEquals(published.version(), flows.get(id).publishedVersion());
        long component = Long.parseLong(components.save(null, new BusinessComponentModels.DraftRequest("guarded_component", "回归保护组件", "", "", draft.document(), null)));
        var componentRules = components.draft(component).rules();
        tests.save(com.yicore.engine.security.ResourceAccessService.Type.COMPONENT, component, new FlowRegressionService.Save("组件结果", new PreviewRequest(componentRules.revision(), componentRules.documentHash(), Map.of("name", "input-private"), Map.of()), Map.of("name", "PRIVATE-OUTPUT")));
        components.save(component, new BusinessComponentModels.DraftRequest("guarded_component", "回归保护组件", "", "", document("CHANGED", true), 1L));
        var componentValid = components.validate(component, 2);
        assertThrows(BizException.class, () -> components.publish(component, new BusinessComponentModels.PublishRequest(2, componentValid.compiledHash())));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_component_version WHERE component_id = ?", Long.class, component));
        assertFalse(json.valueToTree(tests.list(id)).toString().contains("input-private"));
        var current = flows.get(id); assertEquals(409, assertThrows(BizException.class, () -> tests.save(id, new FlowRegressionService.Save("过期", new PreviewRequest(1, draft.documentHash(), Map.of("name", "x"), Map.of()), Map.of("name", "CHANGED")))).getCode());
        var reader = new LoginUser(); reader.setTenantId(1L); reader.setUserId(9982L); reader.setUserName("governance-reader"); reader.setPermissions(Set.of("flow:read")); SecurityContext.set(reader);
        assertEquals(403, assertThrows(BizException.class, () -> tests.run(id, current.revision(), current.documentHash())).getCode());
    }

    @Test void traceShowsImmutableBusinessNamesAndRedactedPublicBoundaryWithSeparateImplementationAccess() throws Exception {
        long id = Long.parseLong(flows.create(new SaveRequest("诊断流程", null, document("PRIVATE-OUTPUT", true)))); var draft = flows.get(id);
        var extracted = extraction.extract(id, new FlowExtractionService.Request(1, draft.documentHash(), Set.of("map"), Map.of(), Map.of(), "trace_component", "客户标准化", "", ""));
        var version = publish(id); draft = flows.get(id);
        var chain = compiler.compile(IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, id, version.version())));
        long execId = cn.hutool.core.util.IdUtil.getSnowflakeNextId(); String traceId = UUID.randomUUID().toString();
        var log = new YcExecLog(); log.setTenantId(1L); log.setId(execId); log.setTraceId(traceId); log.setChainName(draft.code()); log.setChainVersion(version.version().toString()); log.setTraceStatus("COMPLETE"); log.setSuccess(1); log.setStartTime(new Date()); log.setCreateTime(new Date());
        log.setRequestJson("{\"name\":\"input-private\"}"); log.setResponseJson("{\"output\":{\"name\":\"PRIVATE-OUTPUT\"}}"); logs.insert(log);
        var session = traces.open(execId, traceId, 30000); var options = ExecutionOptions.defaults();
        var result = new TreeChainRuntime(compiler, registry).execute(chain, Map.of("name", "input-private"), new ExecutionOptions(traceId, session, options.cancellationSource(), options.clock(), options.executor(), null)); session.flush();
        assertEquals(ExecutionStatus.SUCCEEDED, result.status());
        assertFalse(json.writeValueAsString(com.yicore.engine.flow.FlowDiagnosticSchema.redact(chain, result.output(), false)).contains("PRIVATE-OUTPUT"));
        var implementation = components.draft(Long.parseLong(extracted.componentId())).draft();
        String privateCode = "component_" + extracted.componentId();
        flows.save(id, new SaveRequest("已改名的新草稿", draft.revision(), document("NEW", true)));
        grant(id, "trace:read"); grant(id, "trace:internal:read"); grant(Long.parseLong(extracted.componentId()), "trace:internal:read");
        var reader = new LoginUser(); reader.setTenantId(1L); reader.setUserId(9982L); reader.setUserName("governance-reader"); reader.setPermissions(Set.of("trace:read")); SecurityContext.set(reader);
        var detail = traceService.getByTraceId(traceId); String publicJson = json.writeValueAsString(detail);
        assertFalse(detail.getSteps().isEmpty()); assertTrue(detail.getSteps().stream().anyMatch(s -> "客户标准化".equals(s.getNodeName())));
        assertFalse(publicJson.contains(privateCode)); assertFalse(publicJson.contains("input-private")); assertFalse(publicJson.contains("PRIVATE-OUTPUT"));
        var debug = new com.yicore.engine.domain.vo.YcDebugResultVO(); debug.setChainCode(draft.code()); debug.setChainVersion(version.version().toString()); debug.setData(result.output()); projection.debug(debug);
        assertFalse(json.writeValueAsString(debug.getData()).contains("PRIVATE-OUTPUT"));
        reader.setPermissions(Set.of("trace:read", "trace:internal:read")); SecurityContext.set(reader);
        assertTrue(traceService.getByTraceId(traceId).getSteps().stream().noneMatch(s -> privateCode.equals(s.getChainCode())));
        grant(id, "metrics:read");
        var metricScope = new com.yicore.engine.security.ResourceAccessService.QueryScope(9982L, false, "FLOW", "metrics:read", 1L, false);
        var internalScope = new com.yicore.engine.security.ResourceAccessService.QueryScope(9982L, false, "FLOW", "trace:internal:read", 1L, false);
        var top = steps.selectNodeAgg(new Date(0), new Date(System.currentTimeMillis() + 1000), draft.code(), null, "avgDurationMs", 50, false, metricScope, internalScope);
        assertTrue(top.stream().noneMatch(s -> privateCode.equals(s.getChainCode())));
        jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, 'COMPONENT', ?, 'component:implementation:read')", extracted.componentId());
        reader.setPermissions(Set.of("trace:read", "trace:internal:read", "component:implementation:read")); SecurityContext.set(reader);
        assertTrue(traceService.getByTraceId(traceId).getSteps().stream().anyMatch(s -> privateCode.equals(s.getChainCode()) && s.getComponentPath() != null && !s.getComponentPath().isEmpty()));
    }
    private void grant(long id, String permission) { jdbc.update("INSERT INTO yc_resource_grant(role_id, resource_type, resource_id, permission_code) VALUES (3, 'FLOW', ?, ?)", Long.toString(id), permission); }
    @Test void retirementKeepsPinnedReferencesWhileRevocationStopsNewAdmissionsAndLeavesTheCompiledSnapshotIntact() {
        long id = Long.parseLong(flows.create(new SaveRequest("版本治理", null, document("stable", false)))); var draft = flows.get(id);
        var extracted = extraction.extract(id, new FlowExtractionService.Request(1, draft.documentHash(), Set.of("map"), Map.of(), Map.of(), "lifecycle_component", "版本治理组件", "", ""));
        var version = publish(id);
        var chain = compiler.compile(IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, id, version.version())));
        String manifest = jdbc.queryForObject("SELECT dependencies_json FROM yc_flow_version WHERE chain_id = ? AND version_no = ?", String.class, id, version.version());
        assertTrue(manifest.contains("PLUGIN")); assertTrue(manifest.contains("implementationHash")); assertTrue(manifest.contains("RUNTIME"));
        long component = Long.parseLong(extracted.componentId());
        lifecycle.change(component, 1, new ComponentLifecycleService.Change("PUBLISHED", "RETIRED", "已有调用保留"));
        releases.requireExecutable(chain); assertTrue(components.versions(component).isEmpty());
        var componentDraft = components.draft(component);
        components.publish(component, new BusinessComponentModels.PublishRequest(componentDraft.revision(), componentDraft.rules().validation().compiledHash()));
        assertTrue(flows.validate(id, flows.get(id).revision()).success());
        long other = Long.parseLong(flows.create(new SaveRequest("新增引用", null, flows.get(id).document())));
        assertFalse(flows.validate(other, 1).success());
        lifecycle.change(component, 1, new ComponentLifecycleService.Change("RETIRED", "REVOKED", "紧急撤销"));
        assertThrows(BizException.class, () -> releases.requireExecutable(chain));
        assertEquals(Map.of("name", "stable"), new TreeChainRuntime(compiler, registry).execute(chain, Map.of("name", "x"), ExecutionOptions.defaults()).output());
        lifecycle.change(component, 1, new ComponentLifecycleService.Change("REVOKED", "PUBLISHED", "恢复")); releases.requireExecutable(chain);
        jdbc.update("UPDATE yc_flow_version SET dependencies_json = ? WHERE chain_id = ? AND version_no = ?", "[{\"kind\":\"RUNTIME\",\"code\":\"tree-runtime\",\"hash\":\"incompatible\"}]", id, version.version());
        assertThrows(BizException.class, () -> releases.requireExecutable(chain));
        assertDoesNotThrow(() -> documentCompiler.compile(flows.get(id).document(), chain.code(), "新草稿", version.version()));
    }

    @Test void incompleteFlowAndPinnedComponentManifestsCannotBypassAdmission() throws Exception {
        long id = Long.parseLong(flows.create(new SaveRequest("清单完整性", null, document("stable", false)))); var draft = flows.get(id);
        var extracted = extraction.extract(id, new FlowExtractionService.Request(1, draft.documentHash(), Set.of("map"), Map.of(), Map.of(), "manifest_component", "清单组件", "", ""));
        var version = publish(id);
        var chain = compiler.compile(IrCodec.shared().decode(jdbc.queryForObject("SELECT ir_json FROM yc_chain_version WHERE chain_id = ? AND version_no = ?", String.class, id, version.version())));
        String rootManifest = jdbc.queryForObject("SELECT dependencies_json FROM yc_flow_version WHERE chain_id = ? AND version_no = ?", String.class, id, version.version());
        long componentId = Long.parseLong(extracted.componentId());
        String componentManifest = jdbc.queryForObject("SELECT dependencies_json FROM yc_component_version WHERE component_id = ? AND version_no = 1", String.class, componentId);
        try {
            for (String invalid : List.of("null", "[]", "{}", "[{}]")) {
                jdbc.update("UPDATE yc_flow_version SET dependencies_json = ? WHERE chain_id = ? AND version_no = ?", invalid, id, version.version());
                assertEquals(409, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
            }
            var missingHash = json.readTree(rootManifest);
            for (var entry : missingHash) if ("PLUGIN".equals(entry.path("kind").asText())) ((com.fasterxml.jackson.databind.node.ObjectNode) entry).remove("hash");
            jdbc.update("UPDATE yc_flow_version SET dependencies_json = ? WHERE chain_id = ? AND version_no = ?", missingHash.toString(), id, version.version());
            assertEquals(409, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
            jdbc.update("UPDATE yc_flow_version SET dependencies_json = ? WHERE chain_id = ? AND version_no = ?", rootManifest, id, version.version());
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                    jdbc.update("UPDATE yc_component_version SET dependencies_json = NULL WHERE component_id = ? AND version_no = 1", componentId));
            for (String invalid : List.of("[]", rootManifest)) {
                jdbc.update("UPDATE yc_component_version SET dependencies_json = ? WHERE component_id = ? AND version_no = 1", invalid, componentId);
                assertEquals(409, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
                assertEquals(409, assertThrows(BizException.class, () -> releases.requireDraftDependencies(chain, 1)).getCode());
            }
        } finally {
            jdbc.update("UPDATE yc_flow_version SET dependencies_json = ? WHERE chain_id = ? AND version_no = ?", rootManifest, id, version.version());
            jdbc.update("UPDATE yc_component_version SET dependencies_json = ? WHERE component_id = ? AND version_no = 1", componentManifest, componentId);
        }
        assertDoesNotThrow(() -> releases.requireExecutable(chain));
    }

    @Test void consumerScopePinsTheQueueAndRechecksDisableAndRevocationBeforeExecution() {
        long id = Long.parseLong(flows.create(new SaveRequest("接入执行", null, document("ok", false)))); var version = publish(id); var flow = flows.get(id);
        String packageHash = deploymentService.deployments(id).getFirst().packageHash();
        deploymentService.promote(id, new FlowDeploymentService.PromotionRequest("development", "test", packageHash, 0));
        deploymentService.promote(id, new FlowDeploymentService.PromotionRequest("test", "production", packageHash, 0));
        jdbc.update("INSERT INTO yc_interaction_consumer(id, consumer_code, consumer_name, crypto_suite, callback_origin, consumer_public_key, consumer_key_fingerprint) VALUES (9983, 'governance-consumer', '测试接入方', 'RSA_AES', 'https://example.test', 'unused', ?)", "a".repeat(64));
        assertThrows(BizException.class, () -> admission.requireConsumer("governance-consumer", flow.code()));
        admission.saveConsumerFlows(9983, List.of(flow.code())); admission.requireConsumer("governance-consumer", flow.code());
        var request = new com.yicore.engine.execute.job.AsyncExecutionEnvelope(flow.code(), Map.of("name", "in"), null, null, "/callback", "governance-consumer", com.yicore.engine.interaction.crypto.InteractionCryptoSuite.RSA_AES, "fingerprint", java.time.Instant.now(), null, null, 1L);
        var accepted = queue.enqueue(request);
        String encrypted = jdbc.queryForObject("SELECT payload_ciphertext FROM yc_execution_job WHERE exec_id = ?", String.class, accepted.execId());
        var stored = payloads.decryptEnvelope(encrypted); assertEquals(version.version().toString(), stored.pinnedVersion()); assertEquals(version.compiledHash(), stored.pinnedHash());
        var options = com.yicore.engine.domain.dto.YcExecuteOptions.builder().executeMode("webhook").consumerCode(stored.consumerCode()).executionTenantId(stored.tenantId()).asyncFlag(true).pinnedVersion(stored.pinnedVersion()).pinnedHash(stored.pinnedHash()).build();
        admission.require(flow.code(), options);
        options.setExecutionTenantId(2L);
        assertEquals(403, assertThrows(BizException.class, () -> admission.require(flow.code(), options)).getCode());
        options.setExecutionTenantId(stored.tenantId());
        jdbc.update("UPDATE yc_interaction_consumer SET enable = 0 WHERE id = 9983"); assertThrows(BizException.class, () -> admission.require(flow.code(), options));
        jdbc.update("UPDATE yc_interaction_consumer SET enable = 1 WHERE id = 9983"); admission.saveConsumerFlows(9983, List.of()); assertThrows(BizException.class, () -> admission.require(flow.code(), options));
        var actor = SecurityContext.get(); var reader = new LoginUser(); reader.setTenantId(1L); reader.setUserId(9982L); reader.setUserName("governance-reader"); reader.setPermissions(Set.of("interaction:manage", "flow:execute")); SecurityContext.set(reader);
        assertThrows(BizException.class, () -> admission.saveConsumerFlows(9983, List.of(flow.code()))); SecurityContext.set(actor);
        assertTrue(admission.consumerFlows(9983).isEmpty());
    }

    @Test void scheduledExecutionUsesSavedTargetAndCurrentUserAuthorization() {
        long id = Long.parseLong(flows.create(new SaveRequest("调度执行", null, document("ok", false)))); publish(id); var flow = flows.get(id);
        jdbc.update("INSERT INTO yc_job_trigger(job_key, chain_id, chain_code, cron, params_json, execution_user_id, provider) VALUES ('governance-job', ?, ?, '0 0 0 * * *', '{\"name\":\"saved\"}', 9982, 'local')", id, flow.code());
        grant(id, "flow:execute");
        var forged = new com.yicore.common.job.JobTriggerSpec(); forged.setJobKey("governance-job"); forged.setTriggerId(jdbc.queryForObject("SELECT id FROM yc_job_trigger WHERE job_key = 'governance-job'", Long.class)); forged.setChainCode("untrusted"); forged.setParamsJson("{\"name\":\"forged\"}");
        var execute = org.mockito.Mockito.mock(com.yicore.engine.service.YcExecuteService.class);
        var handler = new com.yicore.engine.job.ChainJobHandler(execute, admission, json);
        handler.execute(forged);
        var request = org.mockito.ArgumentCaptor.forClass(com.yicore.engine.domain.dto.YcDebugRequest.class);
        var options = org.mockito.ArgumentCaptor.forClass(com.yicore.engine.domain.dto.YcExecuteOptions.class);
        org.mockito.Mockito.verify(execute).execute(request.capture(), options.capture());
        assertEquals(flow.code(), request.getValue().getChainName()); assertEquals(Map.of("name", "saved"), request.getValue().getParams()); assertEquals(9982L, options.getValue().getExecutionUserId());
        jdbc.update("UPDATE yc_user SET enabled = 0 WHERE id = 9982"); assertThrows(BizException.class, () -> handler.execute(forged)); jdbc.update("UPDATE yc_user SET enabled = 1 WHERE id = 9982");
        jdbc.update("DELETE FROM yc_resource_grant WHERE role_id = 3 AND resource_type = 'FLOW' AND resource_id = ? AND permission_code = 'flow:execute'", Long.toString(id)); assertThrows(BizException.class, () -> handler.execute(forged));
        grant(id, "flow:execute"); jdbc.update("UPDATE yc_job_trigger SET paused = 1 WHERE job_key = 'governance-job'"); assertThrows(BizException.class, () -> handler.execute(forged));
        org.mockito.Mockito.verifyNoMoreInteractions(execute);
    }
    private Validation publish(long id) { var draft = flows.get(id); var version = flows.validate(id, draft.revision()); assertTrue(version.success(), version.diagnostics().toString()); flows.publish(id, publication(version)); return version; }
    private PublishRequest publication(Validation v) { return new PublishRequest(v.revision(), v.documentHash(), v.version(), v.compiledHash()); }
    private FlowDocument document(String value, boolean sensitive) {
        var schema = Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string", "x-sensitive", sensitive)), "required", List.of("name"));
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", schema, "outputSchema", schema,
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "map", "kind", "MAP", "name", "映射结果", "outputSchema", schema, "inputs", Map.of("name", Map.of("kind", "CONSTANT", "value", value))),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("name", Map.of("kind", "NODE", "nodeId", "map", "path", List.of("name"))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "map"), Map.of("id", "b", "source", "map", "target", "end"))), FlowDocument.class);
    }

    @ParameterizedTest
    @CsvSource({"FLOW,draft", "FLOW,fixture", "FLOW,authorization", "COMPONENT,draft", "COMPONENT,fixture", "COMPONENT,authorization"})
    void slowRegressionAllowsConcurrentWritesAndRejectsTheStalePublication(String kind, String change) throws Exception {
        var owner = ResourceAccessService.Type.valueOf(kind);
        long id = owner == ResourceAccessService.Type.FLOW
                ? Long.parseLong(flows.create(new SaveRequest("并发发布", null, document()))) : component(document());
        var draft = owner == ResourceAccessService.Type.FLOW ? flows.get(id) : null;
        var rules = owner == ResourceAccessService.Type.COMPONENT ? components.draft(id).rules() : null;
        String hash = draft == null ? rules.documentHash() : draft.documentHash();
        long caseId = Long.parseLong(tests.save(owner, id, new FlowRegressionService.Save("固定输出",
                new PreviewRequest(1, hash, Map.of(), Map.of()), Map.of("value", "ok"))));
        var receipt = owner == ResourceAccessService.Type.FLOW ? flows.validate(id, 1) : components.validate(id, 1);
        assertTrue(receipt.success());
        var gate = new Gate();
        doAnswer(call -> {
            var result = call.callRealMethod();
            if (Thread.currentThread().getName().equals("publication-under-test")) gate.pause();
            return result;
        }).when(simulation).run(any(), anyString(), anyString(), any(), anyBoolean(), anyLong(), anyBoolean());
        Runnable publication = () -> {
            if (owner == ResourceAccessService.Type.FLOW) flows.publish(id, publication(receipt));
            else components.publish(id, new BusinessComponentModels.PublishRequest(1, receipt.compiledHash()));
        };
        Runnable mutation = switch (change) {
            case "fixture" -> () -> tests.delete(owner, id, caseId, 1);
            case "authorization" -> this::revokeActor;
            default -> () -> {
                if (owner == ResourceAccessService.Type.FLOW) flows.save(id, new SaveRequest("已编辑", 1L, document()));
                else {
                    var saved = components.draft(id).draft();
                    components.save(id, new BusinessComponentModels.DraftRequest(saved.code(), "已编辑", "", "", document(), 1L));
                }
            };
        };
        var error = race(gate, publication, mutation);
        assertEquals(change.equals("authorization") ? 403 : 409, error.getCode());
        assertNull(jdbc.queryForObject("SELECT published_version_no FROM " + (owner == ResourceAccessService.Type.FLOW ? "yc_chain" : "yc_component") + " WHERE id = ?", Integer.class, id));
    }

    @Test void revokingAnAlreadyCheckedDependencyPreventsTheFinalPointerUpdate() throws Exception {
        long dependency = component(document()); publishComponent(dependency);
        String code = components.draft(dependency).draft().code();
        long id = Long.parseLong(flows.create(new SaveRequest("依赖发布", null, callDocument(code))));
        var receipt = flows.validate(id, 1); assertTrue(receipt.success());
        var gate = new Gate();
        doAnswer(call -> { var result = call.callRealMethod(); gate.pause(); return result; })
                .when(validation).checkPublication(eq(id), eq(receipt.version()), eq(receipt.compiledHash()));
        var error = race(gate, () -> flows.publish(id, publication(receipt)),
                () -> lifecycle.change(dependency, 1, new ComponentLifecycleService.Change("PUBLISHED", "REVOKED", "并发撤销")));
        assertEquals(409, error.getCode());
        assertNull(jdbc.queryForObject("SELECT published_version_no FROM yc_chain WHERE id = ?", Integer.class, id));
    }

    @ParameterizedTest @ValueSource(strings = {"draft", "authorization", "dependency", "account"})
    void extractionPreparationRetainsOnlyNewRowsAndRollsBackOnConcurrentChanges(String change) throws Exception {
        long dependency = component(document()); publishComponent(dependency);
        String dependencyCode = components.draft(dependency).draft().code();
        long id = Long.parseLong(flows.create(new SaveRequest("提取并发", null, callDocument(dependencyCode))));
        var draft = flows.get(id); String extractedCode = "extracted_" + id;
        var request = new FlowExtractionService.Request(1, draft.documentHash(), Set.of("call"), Map.of(), Map.of(), extractedCode, "新组件", "", "");
        var gate = new Gate();
        doAnswer(call -> {
            var result = call.callRealMethod();
            FlowDocument document = call.getArgument(0);
            if (document.nodes().stream().anyMatch(node -> extractedCode.equals(node.componentCode()))) gate.pause();
            return result;
        }).when(documentCompiler).compile(any(), eq(draft.code()), anyString(), anyInt());
        Runnable mutation = switch (change) {
            case "authorization" -> this::revokeActor;
            case "account" -> () -> {
                jdbc.queryForObject("SELECT config_value FROM yc_sys_config WHERE config_key = 'authorization_revision' FOR UPDATE", String.class);
                jdbc.update("UPDATE yc_user SET enabled = 0 WHERE id = ?", actorId);
            };
            case "dependency" -> () -> lifecycle.change(dependency, 1, new ComponentLifecycleService.Change("PUBLISHED", "REVOKED", "提取期间撤销"));
            default -> () -> flows.save(id, new SaveRequest("已编辑原流程", 1L, draft.document()));
        };
        var error = race(gate, () -> extraction.extract(id, request), mutation);
        assertEquals(change.equals("account") ? 401 : change.equals("authorization") ? 403 : 409, error.getCode());
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_component WHERE component_code = ?", Long.class, extractedCode));
        assertEquals(change.equals("draft") ? 2L : 1L, jdbc.queryForObject("SELECT revision FROM yc_chain_draft WHERE id = ?", Long.class, id));
    }

    @Test void publicationRejectsAnOuterTransactionInsteadOfRetainingItsLocks() {
        long id = Long.parseLong(flows.create(new SaveRequest("事务边界", null, document())));
        var receipt = flows.validate(id, 1);
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> new TransactionTemplate(transactions).executeWithoutResult(status -> flows.publish(id, publication(receipt))));
    }

    @Test void extractionRetainsCreatorAccessWithoutGrantingItToOtherRequests() {
        jdbc.update("UPDATE yc_user_role SET role_id = 2 WHERE user_id = ?", actorId);
        platformActor = false;
        actorPermissions = Set.copyOf(jdbc.queryForList("SELECT permission_code FROM yc_role_permission WHERE role_id = 2", String.class));
        SecurityContext.set(actor());
        long dependency = component(document()); publishComponent(dependency);
        long id = Long.parseLong(flows.create(new SaveRequest("开发者提取", null, callDocument(components.draft(dependency).draft().code()))));
        var draft = flows.get(id);
        var result = extraction.extract(id, new FlowExtractionService.Request(1, draft.documentHash(), Set.of("call"), Map.of(), Map.of(), "owned_" + id, "私有组件", "", ""));
        long created = Long.parseLong(result.componentId());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM yc_resource_owner WHERE resource_type = 'COMPONENT' AND resource_id = ? AND user_id = ?", Long.class, result.componentId(), actorId));
        assertNotNull(components.draft(created));
        var outsider = actor(); outsider.setUserId(actorId - 1); SecurityContext.set(outsider);
        assertEquals(403, assertThrows(BizException.class, () -> components.draft(created)).getCode());
    }

    @Test void simultaneousExtractionsByOneActorDoNotUpgradeSharedUserLocks() throws Exception {
        long dependency = component(document()); publishComponent(dependency);
        String code = components.draft(dependency).draft().code();
        long first = Long.parseLong(flows.create(new SaveRequest("并行提取一", null, callDocument(code))));
        long second = Long.parseLong(flows.create(new SaveRequest("并行提取二", null, callDocument(code))));
        var ready = new CountDownLatch(2); var release = new CountDownLatch(1);
        doAnswer(call -> {
            var result = call.callRealMethod(); FlowDocument document = call.getArgument(0);
            if (document.nodes().stream().anyMatch(node -> node.componentCode() != null && node.componentCode().startsWith("parallel_"))) {
                ready.countDown(); assertTrue(release.await(15, TimeUnit.SECONDS));
            }
            return result;
        }).when(documentCompiler).compile(any(), anyString(), anyString(), anyInt());
        var executor = Executors.newFixedThreadPool(2);
        try {
            var pending = new ArrayList<Future<FlowExtractionService.Result>>();
            for (long id : List.of(first, second)) pending.add(executor.submit(() -> asActor(() -> {
                var draft = flows.get(id);
                return extraction.extract(id, new FlowExtractionService.Request(1, draft.documentHash(), Set.of("call"), Map.of(), Map.of(), "parallel_" + id, "并行组件", "", ""));
            })));
            assertTrue(ready.await(15, TimeUnit.SECONDS)); release.countDown();
            for (var task : pending) assertEquals(2, task.get(15, TimeUnit.SECONDS).revision());
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)); }
    }

    @Test void busySourceDraftDoesNotKeepTheGlobalAuthorizationLock() throws Exception {
        long id = Long.parseLong(flows.create(new SaveRequest("锁竞争", null, document())));
        var receipt = flows.validate(id, 1); var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT revision FROM yc_chain_draft WHERE id = ? FOR UPDATE", Long.class, id);
                locked.countDown();
                try { assertTrue(release.await(15, TimeUnit.SECONDS)); } catch (InterruptedException failure) { throw new RuntimeException(failure); }
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var publish = executor.submit(() -> asActor(() -> assertThrows(BizException.class, () -> flows.publish(id, publication(receipt)))));
            assertEquals(409, publish.get(5, TimeUnit.SECONDS).getCode());
            new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.queryForObject(
                    "SELECT config_value FROM yc_sys_config WHERE config_key = 'authorization_revision' FOR UPDATE NOWAIT", String.class));
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)); }
    }

    private BizException race(Gate gate, Runnable publication, Runnable mutation) throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            var pending = executor.submit(() -> asActor(() -> {
                Thread.currentThread().setName("publication-under-test");
                try { publication.run(); return null; } catch (BizException failure) { return failure; }
            }));
            assertTrue(gate.entered.await(15, TimeUnit.SECONDS), "Publication did not reach the slow preparation");
            try {
                var writer = executor.submit(() -> asActor(() -> {
                    new TransactionTemplate(transactions).executeWithoutResult(status -> mutation.run()); return null;
                }));
                writer.get(5, TimeUnit.SECONDS); // Must commit while the publication is still blocked by the gate.
            } finally { gate.release.countDown(); }
            return assertInstanceOf(BizException.class, pending.get(15, TimeUnit.SECONDS));
        } finally {
            gate.release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
    private <T> T asActor(Supplier<T> action) {
        SecurityContext.set(actor()); try { return action.get(); } finally { SecurityContext.clear(); }
    }
    private LoginUser actor() {
        var user = new LoginUser(); user.setUserId(actorId); user.setUserName(username); user.setTenantId(1L); user.setTokenVersion(1L); user.setSuperAdmin(platformActor); user.setPermissions(actorPermissions); return user;
    }
    private void revokeActor() {
        jdbc.queryForObject("SELECT config_value FROM yc_sys_config WHERE config_key = 'authorization_revision' FOR UPDATE", String.class);
        jdbc.update("DELETE FROM yc_user_role WHERE user_id = ?", actorId);
    }
    private long component(FlowDocument document) {
        return Long.parseLong(components.save(null, new BusinessComponentModels.DraftRequest("cmp_" + cn.hutool.core.util.IdUtil.getSnowflakeNextId(), "依赖组件", "", "", document, null)));
    }
    private void publishComponent(long id) {
        var receipt = components.validate(id, 1); assertTrue(receipt.success());
        components.publish(id, new BusinessComponentModels.PublishRequest(1, receipt.compiledHash()));
    }
    private FlowDocument document() {
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", Map.of("type", "object"), "outputSchema", schema(),
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "end", "kind", "END", "inputs", Map.of("value", Map.of("kind", "CONSTANT", "value", "ok")))),
                "edges", List.of(Map.of("id", "edge", "source", "start", "target", "end"))), FlowDocument.class);
    }
    private FlowDocument callDocument(String code) {
        return json.convertValue(Map.of("documentVersion", "2.0", "inputSchema", Map.of("type", "object"), "outputSchema", schema(),
                "nodes", List.of(Map.of("id", "start", "kind", "START"), Map.of("id", "call", "kind", "COMPONENT", "componentCode", code, "componentVersion", 1, "inputs", Map.of()),
                        Map.of("id", "end", "kind", "END", "inputs", Map.of("value", Map.of("kind", "NODE", "nodeId", "call", "path", List.of("value"))))),
                "edges", List.of(Map.of("id", "a", "source", "start", "target", "call"), Map.of("id", "b", "source", "call", "target", "end"))), FlowDocument.class);
    }
    private Map<String, Object> schema() { return Map.of("type", "object", "properties", Map.of("value", Map.of("type", "string")), "required", List.of("value")); }
    private static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicBoolean first = new AtomicBoolean(true);
        void pause() throws InterruptedException {
            if (first.compareAndSet(true, false)) { entered.countDown(); assertTrue(release.await(20, TimeUnit.SECONDS), "Concurrent writer did not release publication"); }
        }
    }
}
