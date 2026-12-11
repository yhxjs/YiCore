/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.yicore.engine.mapper.YcExecutionJobMapper;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import com.yicore.engine.observability.OperationalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AsyncExecutionConfigurationTest {

    private final Path repository = findRepository();

    @Test
    void applicationDeclaresDurableWorkerDefaults() throws IOException {
        String application = read("yicore-server/src/main/resources/application.yml");

        assertTrue(application.contains(
                "max-attempts: ${YICORE_EXECUTION_MAX_ATTEMPTS:3}"));
        assertTrue(application.contains(
                "backoff-ms: ${YICORE_EXECUTION_BACKOFF_MS:5000,30000,300000}"));
        assertTrue(application.contains(
                "lease-duration-ms: ${YICORE_EXECUTION_LEASE_DURATION_MS:60000}"));
        assertTrue(application.contains(
                "heartbeat-delay-ms: ${YICORE_EXECUTION_HEARTBEAT_DELAY_MS:20000}"));
        assertTrue(application.contains(
                "poll-delay-ms: ${YICORE_EXECUTION_POLL_DELAY_MS:1000}"));
        assertTrue(application.contains(
                "recovery-delay-ms: ${YICORE_EXECUTION_RECOVERY_DELAY_MS:10000}"));
        assertTrue(application.contains(
                "shutdown-grace-ms: ${YICORE_EXECUTION_SHUTDOWN_GRACE_MS:30000}"));
        assertTrue(application.contains(
                "thread-name-prefix: ${YICORE_CALLBACK_THREAD_NAME_PREFIX:yicore-callback-}"));
        assertTrue(application.contains(
                "lease-duration-ms: ${YICORE_CALLBACK_LEASE_DURATION_MS:60000}"));
        assertTrue(application.contains(
                "heartbeat-delay-ms: ${YICORE_CALLBACK_HEARTBEAT_DELAY_MS:20000}"));
        assertTrue(application.contains(
                "poll-delay-ms: ${YICORE_CALLBACK_POLL_DELAY_MS:1000}"));
        assertTrue(application.contains(
                "recovery-delay-ms: ${YICORE_CALLBACK_RECOVERY_DELAY_MS:10000}"));
        assertTrue(application.contains(
                "shutdown-grace-ms: ${YICORE_CALLBACK_SHUTDOWN_GRACE_MS:30000}"));
    }

    @Test
    void composePassesDurableWorkerOverrides() throws IOException {
        String compose = read("docker-compose.yml");

        for (String variable : new String[]{
                "YICORE_EXECUTION_MAX_ATTEMPTS",
                "YICORE_EXECUTION_BACKOFF_MS",
                "YICORE_EXECUTION_LEASE_DURATION_MS",
                "YICORE_EXECUTION_HEARTBEAT_DELAY_MS",
                "YICORE_EXECUTION_POLL_DELAY_MS",
                "YICORE_EXECUTION_RECOVERY_DELAY_MS",
                "YICORE_EXECUTION_SHUTDOWN_GRACE_MS"}) {
            assertTrue(compose.contains(variable + ": ${" + variable + ":-"));
        }
    }

    @Test
    void telemetryBindsDueAndExpiredLeaseGauges() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        YcExecutionJobMapper mapper = mock(YcExecutionJobMapper.class);
        YcCallbackDeliveryMapper callbackMapper = mock(YcCallbackDeliveryMapper.class);
        when(mapper.countDue(any(Instant.class))).thenReturn(4L);
        when(mapper.countExpiredLeases(any(Instant.class))).thenReturn(2L);
        when(callbackMapper.countDue(any(Instant.class))).thenReturn(3L);
        when(callbackMapper.countExpiredLeases(any(Instant.class))).thenReturn(1L);
        when(callbackMapper.countDeadLetters()).thenReturn(5L);

        OperationalMetrics metrics = new YicoreTelemetryConfiguration()
                .operationalMetrics(registry, mapper, callbackMapper);

        assertEquals(4, registry.get("yicore.execution.jobs.due").gauge().value());
        assertEquals(2, registry.get("yicore.execution.jobs.expired_leases")
                .gauge().value());
        assertEquals(3, registry.get("yicore.callback.delivery.due").gauge().value());
        assertEquals(1, registry.get("yicore.callback.delivery.expired_leases")
                .gauge().value());
        assertEquals(5, registry.get("yicore.callback.delivery.dead_letters")
                .gauge().value());
    }

    private String read(String relative) throws IOException {
        return Files.readString(repository.resolve(relative));
    }

    private static Path findRepository() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isDirectory(current.resolve("yicore-server"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("YiCore repository root not found");
    }
}
