/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerDiagnosticsTest {
    @ParameterizedTest
    @ValueSource(strings = {"TIMEOUT", "WORKER_EXIT", "PROTOCOL"})
    void failureDiagnosticsExposeMetadataWithoutScriptOutput(String terminal) throws Exception {
        String marker = "synthetic-private-input";
        byte[] diagnostic = ("password=" + marker + " accessToken=" + marker + "\n")
                .repeat(1_024).getBytes(StandardCharsets.UTF_8);
        Logger logger = (Logger) LoggerFactory.getLogger(WorkerClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        FakeWorkerProcess process = new FakeWorkerProcess();
        process.sendReady("worker-1", "groovy");
        try (process;
             WorkerClientFactory factory = new WorkerClientFactory(
                     spec -> process, WorkerClientFactoryTest.config(1_000, 100));
             WorkerClient client = factory.start(WorkerClientFactoryTest.spec());
             var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var reply = worker.submit(() -> {
                process.readExecute();
                // A payload larger than the pipe and capture budgets ensures bytes were captured
                // before faulting, without waiting on private drainer implementation details.
                process.sendStderr(diagnostic);
                switch (terminal) {
                    case "WORKER_EXIT" -> process.exit();
                    case "PROTOCOL" -> process.sendStdout("not-json");
                    default -> { }
                }
                return null;
            });

            ScriptHostFailure failure = assertThrows(ScriptHostFailure.class,
                    () -> client.execute(new ExecuteMessage(
                            ScriptProtocol.EXECUTE, ScriptProtocol.VERSION, "request-1",
                            "execution-1", "node-1", "groovy", "script-1", "v1", "return 1",
                            Map.of(), 1_000, 1_024), Duration.ofSeconds(1)));
            reply.get(2, TimeUnit.SECONDS);

            assertEquals(switch (terminal) {
                case "TIMEOUT" -> ScriptProtocolErrorCodes.TIMEOUT;
                case "WORKER_EXIT" -> ScriptProtocolErrorCodes.WORKER_EXIT;
                default -> ScriptProtocolErrorCodes.PROTOCOL;
            }, failure.code());
            assertEquals(1, appender.list.size());
            ILoggingEvent event = appender.list.getFirst();
            assertEquals("WARN", event.getLevel().toString());
            assertTrue(event.getFormattedMessage().contains("terminal=" + terminal));
            assertTrue(event.getFormattedMessage().contains("code=" + failure.code()));
            assertTrue(event.getFormattedMessage().contains("truncated=true"));
            assertFalse(event.getFormattedMessage().contains(marker));
            assertFalse(event.getFormattedMessage().contains("password="));
            assertFalse(event.getFormattedMessage().contains("accessToken="));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
