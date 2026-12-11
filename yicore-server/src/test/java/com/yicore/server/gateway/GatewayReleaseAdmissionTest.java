/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.api.gateway.GatewayActionContract;
import com.yicore.api.gateway.GatewayProtocol;
import com.yicore.engine.runtime.action.ActionTriggerProcessor;
import com.yicore.engine.runtime.action.ActionTriggerRuntimeComponent;
import com.yicore.engine.runtime.error.RuntimeComponentFailureMapper;
import com.yicore.engine.runtime.normalize.NormalizedComponentConfigCodec;
import com.yicore.engine.runtime.registry.PublishedArtifactLoader;
import com.yicore.engine.runtime.registry.ReleaseDependencies;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.ir.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Exercises actual admission SQL without an authenticated request or an external gateway. */
class GatewayReleaseAdmissionTest {
    private JdbcTemplate jdbc;
    private ReleaseDependencies releases;
    private CompiledChain chain;

    @BeforeEach
    void setUp() throws Exception {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:gateway_admission_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE yc_tenant(id BIGINT PRIMARY KEY, enabled INT)");
        jdbc.execute("CREATE TABLE yc_chain_draft(chain_code VARCHAR PRIMARY KEY, tenant_id BIGINT)");
        jdbc.execute("CREATE TABLE yc_chain(id BIGINT PRIMARY KEY, chain_name VARCHAR, tenant_id BIGINT)");
        jdbc.execute("CREATE TABLE yc_flow_version(chain_id BIGINT, version_no INT, dependencies_json VARCHAR)");
        jdbc.execute("CREATE TABLE yc_gateway_provider(gateway_code VARCHAR PRIMARY KEY, tenant_id BIGINT, enabled INT, actions_json VARCHAR)");
        jdbc.update("INSERT INTO yc_tenant VALUES (1,1), (2,1)");
        jdbc.update("INSERT INTO yc_chain_draft VALUES ('flow',1)");
        jdbc.update("INSERT INTO yc_chain VALUES (10,'flow',1)");
        var json = new ObjectMapper();
        var action = new GatewayProtocol.Action("send", "Send", "", true, List.of());
        jdbc.update("INSERT INTO yc_gateway_provider VALUES ('notify',1,1,?)", json.writeValueAsString(List.of(action)));
        var registry = new MutableComponentRegistry();
        registry.register(new ActionTriggerRuntimeComponent(mock(ActionTriggerProcessor.class),
                new NormalizedComponentConfigCodec(), mock(RuntimeComponentFailureMapper.class)));
        var node = json.convertValue(Map.of("id", "action", "type", "COMPONENT", "component", "actionTrigger",
                "config", Map.of("subjectCode", "notify", "actionCode", "send", "voidReturn", true, "actionContractHash", GatewayActionContract.hash(action))), NodeDefinition.class);
        chain = new DefaultRuntimeCompiler(registry, (code, version) -> null).compile(new IrDocument("1.1",
                new ChainDefinition("flow", "Flow", "1", node, List.of()), ExecutionLimits.defaults(), UiMetadata.empty()));
        releases = new ReleaseDependencies(mock(PublishedArtifactLoader.class), jdbc,
                mock(com.yicore.engine.runtime.registry.ScriptWorkerIdentity.class));
        jdbc.update("INSERT INTO yc_flow_version VALUES (10,1,?)", json.writeValueAsString(releases.describe(chain)));
    }

    @Test
    void publishedGatewayContractMustStillMatch() throws Exception {
        assertDoesNotThrow(() -> releases.requireExecutable(chain));
        var changed = new GatewayProtocol.Action("send", "Send", "", false, List.of());
        jdbc.update("UPDATE yc_gateway_provider SET actions_json = ?", new ObjectMapper().writeValueAsString(List.of(changed)));
        assertEquals(409, assertThrows(BizException.class, () -> releases.requireExecutable(chain)).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> releases.requireDraftDependencies(chain, 1)).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> releases.requireComponentDependencies(chain, 1)).getCode());
    }

    @Test
    void validationRejectsMissingActionContract() {
        var registry = new MutableComponentRegistry();
        registry.register(new ActionTriggerRuntimeComponent(mock(ActionTriggerProcessor.class),
                new NormalizedComponentConfigCodec(), new RuntimeComponentFailureMapper()));
        var node = new ObjectMapper().convertValue(Map.of("id", "action", "type", "COMPONENT", "component", "actionTrigger",
                "config", Map.of("subjectCode", "notify", "actionCode", "send", "voidReturn", true, "failOnError", false)), NodeDefinition.class);
        var validation = new com.yicore.engine.validate.IrReferenceValidationService(
                mock(com.yicore.engine.mapper.YcScriptMapper.class),
                mock(com.yicore.engine.mapper.YcScriptVersionMapper.class), registry,
                mock(com.yicore.engine.action.ActionRegistry.class));
        var issues = new java.util.ArrayList<com.yicore.engine.validate.ValidateIssue>();
        validation.validate(new IrDocument("1.1", new ChainDefinition("flow", "Flow", "1", node, List.of()),
                ExecutionLimits.defaults(), UiMetadata.empty()), issues);
        assertTrue(issues.stream().anyMatch(issue -> "CONFIG_REQUIRED".equals(issue.getCode())
                && issue.getMessage().contains("actionContractHash")));
    }

    @Test
    void transferredPublishedFlowCannotUseOriginalTenantsGateway() {
        assertDoesNotThrow(() -> releases.requireExecutable(chain));
        jdbc.update("UPDATE yc_chain_draft SET tenant_id = 2");
        jdbc.update("UPDATE yc_chain SET tenant_id = 2");
        assertForbidden(() -> releases.requireExecutable(chain));
        jdbc.update("UPDATE yc_gateway_provider SET tenant_id = 2");
        assertDoesNotThrow(() -> releases.requireExecutable(chain));
    }

    @Test
    void draftsAndComponentsAlsoRequireAnEnabledGatewayInTheirTenant() {
        assertDoesNotThrow(() -> releases.requireDraftDependencies(chain, 1));
        assertDoesNotThrow(() -> releases.requireComponentDependencies(chain, 1));
        assertForbidden(() -> releases.requireDraftDependencies(chain, 2));
        assertForbidden(() -> releases.requireComponentDependencies(chain, 2));
        jdbc.update("UPDATE yc_gateway_provider SET enabled = 0");
        assertForbidden(() -> releases.requireExecutable(chain));
        jdbc.update("DELETE FROM yc_gateway_provider");
        assertForbidden(() -> releases.requireExecutable(chain));
    }

    private static void assertForbidden(org.junit.jupiter.api.function.Executable action) {
        assertEquals(403, assertThrows(BizException.class, action).getCode());
    }
}
