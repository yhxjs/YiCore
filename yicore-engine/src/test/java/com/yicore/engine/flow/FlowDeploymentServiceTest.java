/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.cluster.RegistryClusterSyncProperties;
import com.yicore.engine.cluster.RegistryClusterSyncPublisher;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistryInstanceId;
import com.yicore.engine.cluster.RegistrySyncRedisBridge;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.security.ResourceAccessService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class FlowDeploymentServiceTest {
    private static final String HASH_ONE = "a".repeat(64);
    private static final String HASH_TWO = "b".repeat(64);

    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final RegistryClusterSyncPublisherPort publisher = mock(RegistryClusterSyncPublisherPort.class);
    private final FlowReleasePackageService releasePackages = mock(FlowReleasePackageService.class);
    private JdbcTemplate jdbc;
    private FlowDeploymentService service;

    @BeforeEach
    void setUp() {
        LoginUser actor = new LoginUser();
        actor.setUserId(1L);
        actor.setUserName("operator");
        actor.setTenantId(9L);
        SecurityContext.set(actor);
        TransactionSynchronizationManager.initSynchronization();
        jdbc = jdbc(5L);
        org.mockito.Mockito.when(access.tenantId(ResourceAccessService.Type.FLOW, 7L)).thenReturn(9L);
        service = new FlowDeploymentService(jdbc, new ObjectMapper(), access, publisher, releasePackages);
        org.mockito.Mockito.when(releasePackages.require(7L, HASH_ONE)).thenReturn(
                new FlowReleasePackageService.ReleasePackage(HASH_ONE, 1, HASH_ONE, "c".repeat(64), List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContext.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void transactionProxyStartsAndRollsBackRejectedPromotion() {
        TransactionSynchronizationManager.clearSynchronization();
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        TransactionStatus transaction = mock(TransactionStatus.class);
        org.mockito.Mockito.when(transactions.getTransaction(any())).thenReturn(transaction);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(TransactionConfiguration.class);
            context.registerBean(PlatformTransactionManager.class, () -> transactions);
            context.registerBean(FlowDeploymentService.class, () -> service);
            context.refresh();

            FlowDeploymentService managed = context.getBean(FlowDeploymentService.class);
            assertTrue(AopUtils.isCglibProxy(managed));
            assertThrows(BizException.class, () -> managed.promote(7L, null));
            verify(transactions).rollback(transaction);
            verifyNoInteractions(jdbc, access, publisher);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TransactionConfiguration { }

    @Test
    void listsRecentHistoryForOneEnabledEnvironment() {
        List<FlowDeploymentService.History> history = service.history(7L, "production");

        assertEquals(1, history.size());
        assertEquals("42", history.getFirst().id());
        assertEquals("production", history.getFirst().environmentCode());
        assertEquals(1, history.getFirst().version());
        assertEquals(HASH_ONE, history.getFirst().packageHash());
        assertEquals(2, history.getFirst().previousVersion());
        assertEquals("operator", history.getFirst().deployedBy());
        verify(access).require(ResourceAccessService.Type.FLOW, 7L, "flow:read");
    }

    @Test
    void rollbackCreatesNewRevisionAndPublishesOnlyAfterCommit() {
        var reconciler = mock(RegistryClusterSyncPublisher.Reconciler.class);
        var bridge = mock(RegistrySyncRedisBridge.class);
        var properties = new RegistryClusterSyncProperties();
        properties.setEnabled(true);
        var realPublisher = new RegistryClusterSyncPublisher(properties, new RegistryInstanceId(), bridge, reconciler);
        service = new FlowDeploymentService(jdbc, new ObjectMapper(), access, realPublisher, releasePackages);
        service.rollback(7L, new FlowDeploymentService.RollbackRequest("production", "42", 5L));

        verify(jdbc).update(contains("INSERT INTO yc_flow_deployment("), eq(7L), eq("production"),
                eq(1), eq(HASH_ONE), eq(HASH_ONE), eq(6L), eq("operator"));
        verify(jdbc).update(contains("INSERT INTO yc_flow_deployment_history"), eq(7L),
                eq("production"), eq(1), eq(HASH_ONE), eq(HASH_ONE), eq(2), eq("operator"));
        verify(jdbc).update(contains("INSERT INTO yc_audit_log"), eq(1L), eq("operator"),
                eq("flow:rollback"), eq("7"), anyString(), eq(9L));
        verify(jdbc).update(startsWith("UPDATE yc_chain SET registry_revision = ?"),
                eq(18L), eq(7L), eq(17L));
        verifyNoInteractions(reconciler, bridge);

        TransactionSynchronizationManager.getSynchronizations().getFirst().afterCommit();

        verify(reconciler).reconcileAuthoritativeState();
        verify(bridge).publish(eq(RegistryClusterSyncPublisher.CHANNEL), org.mockito.ArgumentMatchers.argThat(
                event -> "orders".equals(event.resourceCode())
                        && "1".equals(event.version()) && HASH_ONE.equals(event.hash())
                        && event.governanceRevision() == 18L));
    }

    @Test
    void staleTargetRevisionRejectsRollbackWithoutWritingOrPublishing() {
        BizException failure = assertThrows(BizException.class, () -> service.rollback(7L,
                new FlowDeploymentService.RollbackRequest("production", "42", 4L)));

        assertEquals(409, failure.getCode());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(publisher);
        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
    }

    @Test
    void invalidHistoryIdIsRejectedBeforeDatabaseAccess() {
        BizException failure = assertThrows(BizException.class, () -> service.rollback(7L,
                new FlowDeploymentService.RollbackRequest("production", "0 OR 1=1", 5L)));

        assertEquals(400, failure.getCode());
        verifyNoInteractions(jdbc, access, publisher);
    }

    private static JdbcTemplate jdbc(long currentRevision) {
        return mock(JdbcTemplate.class, invocation -> {
            String method = invocation.getMethod().getName();
            if ("queryForList".equals(method)) return List.of(3);
            if ("update".equals(method)) return 1;
            if (!"query".equals(method))
                return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);

            String sql = invocation.getArgument(0);
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = (RowMapper<Object>) invocation.getArgument(1);
            ResultSet row = mock(ResultSet.class);
            if (sql.contains("SELECT chain_name, tenant_id")) {
                org.mockito.Mockito.when(row.getString(1)).thenReturn("orders");
                org.mockito.Mockito.when(row.getLong(2)).thenReturn(9L);
                org.mockito.Mockito.when(row.getInt(3)).thenReturn(1);
                org.mockito.Mockito.when(row.getString(4)).thenReturn("0");
                org.mockito.Mockito.when(row.getLong(5)).thenReturn(17L);
            } else if (sql.contains("DATE_FORMAT(deploy_time")) {
                org.mockito.Mockito.when(row.getString(1)).thenReturn("42");
                org.mockito.Mockito.when(row.getString(2)).thenReturn("production");
                org.mockito.Mockito.when(row.getInt(3)).thenReturn(1);
                org.mockito.Mockito.when(row.getString(4)).thenReturn(HASH_ONE);
                org.mockito.Mockito.when(row.getString(5)).thenReturn(HASH_ONE);
                org.mockito.Mockito.when(row.getObject(6, Integer.class)).thenReturn(2);
                org.mockito.Mockito.when(row.getString(7)).thenReturn("operator");
                org.mockito.Mockito.when(row.getString(8)).thenReturn("2026-12-10 12:00:00");
            } else if (sql.contains("FROM yc_flow_deployment_history")) {
                org.mockito.Mockito.when(row.getInt(1)).thenReturn(1);
                org.mockito.Mockito.when(row.getString(2)).thenReturn(HASH_ONE);
                org.mockito.Mockito.when(row.getString(3)).thenReturn(HASH_ONE);
            } else if (sql.contains("validate_report_json")) {
                org.mockito.Mockito.when(row.getString(1)).thenReturn(HASH_ONE);
                org.mockito.Mockito.when(row.getString(2)).thenReturn("{\"passed\":true}");
            } else if (sql.contains("SELECT dependencies_json")) {
                org.mockito.Mockito.when(row.getString(1)).thenReturn("[]");
            } else if (sql.contains("FROM yc_flow_deployment WHERE")) {
                org.mockito.Mockito.when(row.getInt(1)).thenReturn(2);
                org.mockito.Mockito.when(row.getString(2)).thenReturn(HASH_TWO);
                org.mockito.Mockito.when(row.getString(3)).thenReturn(HASH_TWO);
                org.mockito.Mockito.when(row.getLong(4)).thenReturn(currentRevision);
            } else {
                throw new AssertionError("Unexpected SQL query: " + sql);
            }
            return List.of(mapper.mapRow(row, 0));
        });
    }
}
