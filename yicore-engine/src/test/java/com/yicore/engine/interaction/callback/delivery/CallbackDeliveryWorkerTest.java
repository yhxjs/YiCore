/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.cluster.RegistryInstanceId;
import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.execute.ExecutionProperties;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackAttemptResult;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender.CallbackDeliveryOutcome;
import com.yicore.engine.interaction.callback.EncryptedWebhookCallbackSender;
import com.yicore.engine.interaction.callback.HttpEncryptedWebhookCallbackSender;
import com.yicore.engine.interaction.callback.InteractionCallbackTargetPolicy;
import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.config.InteractionScopeType;
import com.yicore.engine.interaction.config.ResolvedInteractionKey;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessResourceException;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CallbackDeliveryWorkerTest {

    private static final Instant NOW = Instant.parse("2026-08-05T04:00:00Z");
    private static final String OWNER = "node-a";
    private static final String CLAIM_OWNER = OWNER + ":claim-100";

    @Mock
    private CallbackDeliveryLeaseService leases;
    @Mock
    private CallbackDeliveryPayloadCodec codec;
    @Mock
    private EncryptedWebhookCallbackSender sender;
    @Mock
    private CallbackDeliveryLogMirror logMirror;
    @Mock
    private RegistryInstanceId instanceId;

    private ExecutionProperties properties;
    private CallbackDeliveryWorker worker;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        properties = new ExecutionProperties();
        properties.getCallback().setBackoffMs("5000,30000,300000");
        meterRegistry = new SimpleMeterRegistry();
        when(instanceId.get()).thenReturn(OWNER);
        worker = worker(Runnable::run);
    }

    @Test
    void pollingClaimsDueDeliveryWithConfiguredLease() {
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(delivery)
                .thenReturn(null);
        stubDelivered(delivery);

        assertEquals(1, worker.poll());

        verify(leases, times(2)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
        verify(leases).finishDelivered(100L, CLAIM_OWNER, 204, NOW);
        assertEquals(1, callbackMetric("sync", "claimed"));
        assertEquals(1, callbackMetric("sync", "delivered"));
    }

    @Test
    void pollingFillsAvailableCallbackCapacityInOneRun() {
        properties.getCallback().setMaxInFlight(3);
        List<Runnable> submissions = new ArrayList<>();
        worker = worker(submissions::add);
        YcCallbackDelivery first = claimedDelivery(1, 3);
        YcCallbackDelivery second = claimedDelivery(1, 3);
        YcCallbackDelivery third = claimedDelivery(1, 3);
        first.setDeliveryId(99L);
        second.setDeliveryId(100L);
        third.setDeliveryId(101L);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, second, third);

        assertEquals(3, worker.poll());

        assertEquals(3, submissions.size());
        verify(leases, times(3)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
        assertEquals(3, callbackMetric("sync", "claimed"));
    }

    @Test
    void sendsStableDeliveryKeyAndCompletesOwnedDelivery() {
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        CallbackDeliveryEnvelope envelope = envelope();
        when(codec.decrypt("ciphertext")).thenReturn(envelope);
        when(sender.sendOnce(
                envelope.context(), envelope.callbackPath(), envelope.payload(),
                42L, "key-42"))
                .thenReturn(new CallbackAttemptResult(
                        CallbackDeliveryOutcome.DELIVERED, 204, null, null));
        when(leases.finishDelivered(100L, CLAIM_OWNER, 204, NOW)).thenReturn(true);

        worker.process(delivery);

        verify(sender).sendOnce(
                envelope.context(), "/callbacks/result", envelope.payload(),
                42L, "key-42");
        verify(leases).finishDelivered(100L, CLAIM_OWNER, 204, NOW);
        verify(logMirror).update(42L, 1, "SUCCESS");
    }

    @Test
    void retryableFailureReturnsOwnedDeliveryToPendingWithBackoff() {
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(codec.decrypt("ciphertext")).thenReturn(envelope());
        when(sender.sendOnce(any(), any(), any(), any(), any()))
                .thenReturn(new CallbackAttemptResult(
                        CallbackDeliveryOutcome.RETRYABLE,
                        503,
                        "HTTP_RETRYABLE",
                        "callback returned HTTP 503"));
        when(leases.requeueOwned(
                100L, CLAIM_OWNER, NOW.plusSeconds(5), 503,
                "HTTP_RETRYABLE", "callback returned HTTP 503", NOW))
                .thenReturn(true);

        worker.process(delivery);

        verify(leases).requeueOwned(
                100L, CLAIM_OWNER, NOW.plusSeconds(5), 503,
                "HTTP_RETRYABLE", "callback returned HTTP 503", NOW);
        verify(logMirror).update(42L, 1, "PENDING");
        assertEquals(1, callbackMetric("sync", "retried"));
    }

    @Test
    void exhaustedRetryableFailureCreatesDeadLetter() {
        YcCallbackDelivery delivery = claimedDelivery(3, 3);
        when(codec.decrypt("ciphertext")).thenReturn(envelope());
        when(sender.sendOnce(any(), any(), any(), any(), any()))
                .thenReturn(new CallbackAttemptResult(
                        CallbackDeliveryOutcome.RETRYABLE,
                        503,
                        "HTTP_RETRYABLE",
                        "callback returned HTTP 503"));
        when(leases.finishDeadLetter(
                100L, CLAIM_OWNER, 503,
                "HTTP_RETRYABLE", "callback returned HTTP 503", NOW))
                .thenReturn(true);

        worker.process(delivery);

        verify(leases).finishDeadLetter(
                100L, CLAIM_OWNER, 503,
                "HTTP_RETRYABLE", "callback returned HTTP 503", NOW);
        verify(leases, never()).requeueOwned(
                any(), any(), any(), any(), any(), any(), any());
        verify(logMirror).update(42L, 3, "FAILED");
        assertEquals(1, callbackMetric("sync", "dead_lettered"));
    }

    @Test
    void permanentFailureCreatesDeadLetterImmediately() {
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(codec.decrypt("ciphertext")).thenReturn(envelope());
        when(sender.sendOnce(any(), any(), any(), any(), any()))
                .thenReturn(new CallbackAttemptResult(
                        CallbackDeliveryOutcome.PERMANENT,
                        400,
                        "HTTP_PERMANENT",
                        "callback returned HTTP 400"));
        when(leases.finishDeadLetter(
                100L, CLAIM_OWNER, 400,
                "HTTP_PERMANENT", "callback returned HTTP 400", NOW))
                .thenReturn(true);

        worker.process(delivery);

        verify(leases).finishDeadLetter(
                100L, CLAIM_OWNER, 400,
                "HTTP_PERMANENT", "callback returned HTTP 400", NOW);
        verify(logMirror).update(42L, 1, "FAILED");
        assertEquals(1, callbackMetric("sync", "dead_lettered"));
    }

    @Test
    void payloadDecryptionFailureCreatesPermanentDeadLetter() {
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(codec.decrypt("ciphertext")).thenThrow(new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED, "ciphertext invalid"));
        when(leases.finishDeadLetter(
                100L, CLAIM_OWNER, null,
                "PAYLOAD_DECRYPTION_FAILED", "ciphertext invalid", NOW))
                .thenReturn(true);

        worker.process(delivery);

        verifyNoInteractions(sender);
        verify(leases).finishDeadLetter(
                100L, CLAIM_OWNER, null,
                "PAYLOAD_DECRYPTION_FAILED", "ciphertext invalid", NOW);
        verify(logMirror).update(42L, 1, "FAILED");
    }

    @Test
    void authenticatedNullEnvelopeIsRejectedBeforeCallbackPreparation() {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 7);
        var cipher = new com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher(
                java.util.Base64.getEncoder().encodeToString(key));
        codec = new CallbackDeliveryPayloadCodec(
                new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(), cipher);
        worker = worker(Runnable::run);
        var delivery = claimedDelivery(1, 3);
        delivery.setPayloadCiphertext(cipher.encrypt("null".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        worker.process(delivery);

        verifyNoInteractions(sender);
        verify(leases).finishDeadLetter(100L, CLAIM_OWNER, null,
                "PAYLOAD_DECRYPTION_FAILED", "回调交付载荷解密失败", NOW);
        verify(leases, never()).finishDelivered(any(), any(), any(), any());
    }

    @Test
    void rejectedLocalSubmissionRequeuesWithoutConsumingAttempt() {
        worker = worker(command -> {
            throw new RejectedExecutionException("full");
        });
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60))).thenReturn(delivery);
        when(leases.requeueRejectedClaim(
                100L, CLAIM_OWNER, NOW,
                "LOCAL_EXECUTOR_REJECTED", "local callback capacity rejected claim", NOW))
                .thenReturn(true);

        assertEquals(0, worker.poll());

        verify(leases).requeueRejectedClaim(
                100L, CLAIM_OWNER, NOW,
                "LOCAL_EXECUTOR_REJECTED", "local callback capacity rejected claim", NOW);
        verify(logMirror).update(42L, 0, "PENDING");
        verifyNoInteractions(codec, sender);
        assertEquals(1, callbackMetric("sync", "claimed"));
        assertEquals(1, callbackMetric("sync", "retried"));
    }

    @Test
    void submissionFailureDoesNotAbortRemainingClaimsInPollRound() {
        Logger logger = (Logger) LoggerFactory.getLogger(CallbackDeliveryWorker.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        AtomicInteger submissions = new AtomicInteger();
        List<Runnable> collected = new ArrayList<>();
        worker = worker(command -> {
            if (submissions.incrementAndGet() == 1) {
                throw new IllegalStateException("executor broken");
            }
            collected.add(command);
        });
        YcCallbackDelivery first = claimedDelivery(1, 3);
        YcCallbackDelivery second = claimedDelivery(1, 3);
        first.setDeliveryId(99L);
        second.setDeliveryId(100L);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, second)
                .thenReturn(null);

        Integer submitted = assertDoesNotThrow(() -> worker.poll());
        assertEquals(1, submitted);

        logger.detachAppender(appender);
        appender.stop();

        assertEquals(1, collected.size());
        verify(leases, times(3)).claimNext(OWNER, NOW, NOW.plusSeconds(60));
        assertEquals(2, callbackMetric("sync", "claimed"));
        List<ILoggingEvent> errors = appender.list.stream()
                .filter(event -> event.getLevel() == Level.ERROR)
                .toList();
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getFormattedMessage().contains("deliveryId=99"));
        assertTrue(errors.get(0).getFormattedMessage().contains("deliveryKey=key-42"));
        assertNotNull(errors.get(0).getThrowableProxy());
    }

    @Test
    void heartbeatRenewsOnlyActiveDeliveryAfterClaimsStop() {
        AtomicReference<Runnable> submitted = new AtomicReference<>();
        worker = worker(submitted::set);
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(delivery)
                .thenReturn(null);
        when(leases.renewOwnedLease(100L, CLAIM_OWNER, NOW.plusSeconds(60), NOW))
                .thenReturn(true);

        assertEquals(1, worker.poll());
        worker.stopClaiming();

        assertEquals(1, worker.renewLeases());
        assertEquals(0, worker.poll());
        verify(leases).renewOwnedLease(100L, CLAIM_OWNER, NOW.plusSeconds(60), NOW);
    }

    @Test
    void oldClaimFinallyDoesNotRemoveReclaimedDeliveryFromHeartbeat() {
        List<Runnable> submissions = new ArrayList<>();
        worker = worker(submissions::add);
        YcCallbackDelivery first = claimedDelivery(1, 3);
        YcCallbackDelivery reclaimed = claimedDelivery(2, 3);
        reclaimed.setLeaseOwner(OWNER + ":reclaimed");
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(first, null, reclaimed, null);
        when(codec.decrypt("ciphertext")).thenThrow(new IllegalStateException("old payload"));
        when(leases.renewOwnedLease(100L, reclaimed.getLeaseOwner(), NOW.plusSeconds(60), NOW))
                .thenReturn(true);

        assertEquals(1, worker.poll());
        assertEquals(1, worker.poll());
        submissions.get(0).run();
        worker.stopClaiming();

        assertEquals(1, worker.renewLeases());
        verify(leases).finishDeadLetter(100L, first.getLeaseOwner(), null,
                "PAYLOAD_DECRYPTION_FAILED", "old payload", NOW);
        verify(leases).renewOwnedLease(100L, reclaimed.getLeaseOwner(), NOW.plusSeconds(60), NOW);
    }

    @Test
    void startupAndPeriodicRecoveryReturnExpiredLeasesToPending() {
        when(leases.recoverExpired(NOW)).thenReturn(2, 1);

        worker.recoverOnStartup();

        assertEquals(1, worker.recoverExpiredLeases());
        verify(leases, org.mockito.Mockito.times(2)).recoverExpired(NOW);
        assertEquals(3, callbackMetric("unknown", "recovered"));
    }

    @Test
    void stoppingPreventsNewClaimsWhenNoDeliveryIsActive() {
        worker.stopClaiming();

        assertEquals(0, worker.poll());
        assertEquals(0, worker.renewLeases());
        verifyNoInteractions(leases, codec, sender, logMirror);
    }

    @Test
    void dedicatedHeartbeatExecutorRenewsUntilShutdown() throws Exception {
        properties.getCallback().setHeartbeatDelayMs(10);
        AtomicReference<Runnable> submitted = new AtomicReference<>();
        CallbackDeliveryWorker scheduledWorker = worker(submitted::set);
        YcCallbackDelivery delivery = claimedDelivery(1, 3);
        when(leases.claimNext(OWNER, NOW, NOW.plusSeconds(60)))
                .thenReturn(delivery)
                .thenReturn(null);
        when(leases.renewOwnedLease(100L, CLAIM_OWNER, NOW.plusSeconds(60), NOW))
                .thenReturn(true);

        assertEquals(1, scheduledWorker.poll());
        scheduledWorker.startHeartbeat();
        try {
            verify(leases, org.mockito.Mockito.timeout(2000).atLeast(2))
                    .renewOwnedLease(100L, CLAIM_OWNER, NOW.plusSeconds(60), NOW);
        } finally {
            scheduledWorker.stopClaiming();
        }
    }

    private CallbackDeliveryWorker worker(java.util.concurrent.Executor executor) {
        CallbackDeliveryWorker result = new CallbackDeliveryWorker(
                leases,
                codec,
                sender,
                logMirror,
                properties,
                instanceId,
                executor,
                Clock.fixed(NOW, ZoneOffset.UTC));
        result.setOperationalMetrics(new OperationalMetrics(meterRegistry));
        return result;
    }

    private void stubDelivered(YcCallbackDelivery delivery) {
        CallbackDeliveryEnvelope envelope = envelope();
        when(codec.decrypt("ciphertext")).thenReturn(envelope);
        when(sender.sendOnce(
                envelope.context(), envelope.callbackPath(), envelope.payload(),
                delivery.getExecId(), delivery.getDeliveryKey()))
                .thenReturn(new CallbackAttemptResult(
                        CallbackDeliveryOutcome.DELIVERED, 204, null, null));
        when(leases.finishDelivered(
                delivery.getDeliveryId(), CLAIM_OWNER, 204, NOW)).thenReturn(true);
    }

    private static YcCallbackDelivery claimedDelivery(int attempts, int maxAttempts) {
        YcCallbackDelivery delivery = new YcCallbackDelivery();
        delivery.setDeliveryId(100L);
        delivery.setExecId(42L);
        delivery.setTraceId("trace-42");
        delivery.setSource(CallbackDeliverySource.SYNC.name());
        delivery.setEventType(CallbackDeliveryEventType.CHAIN_FINISHED.name());
        delivery.setDeliveryKey("key-42");
        delivery.setPayloadCiphertext("ciphertext");
        delivery.setStatus(CallbackDeliveryStatus.IN_FLIGHT.name());
        delivery.setAttemptCount(attempts);
        delivery.setMaxAttempts(maxAttempts);
        delivery.setLeaseOwner(CLAIM_OWNER);
        delivery.setLeaseUntil(NOW.plusSeconds(60));
        return delivery;
    }

    private static CallbackDeliveryEnvelope envelope() {
        CallbackPayload payload = new CallbackPayload();
        payload.setTraceId("trace-42");
        payload.setExecId(42L);
        payload.setChainName("orders");
        payload.setSuccess(true);
        payload.setStatus("SUCCESS");
        return new CallbackDeliveryEnvelope(
                new WebhookRequestContext(
                        "consumer-a",
                        InteractionCryptoSuite.RSA_AES,
                        "fingerprint",
                        NOW.minusSeconds(60), 1L),
                "/callbacks/result",
                payload);
    }

    private double callbackMetric(String source, String outcome) {
        return meterRegistry.get("yicore.callback.delivery.jobs")
                .tags("source", source, "outcome", outcome)
                .counter().count();
    }

    @ParameterizedTest
    @CsvSource({"consumer, transient, 1", "key, transient, 1", "consumer, unavailable, 1",
            "consumer, transient, 3", "consumer, disabled, 1"})
    void preparationFailuresFollowDeliveryRetryPolicy(String lookup, String kind, int attempts) throws Exception {
        var consumers = mock(InteractionConsumerService.class);
        var keys = mock(InteractionOwnKeyService.class);
        var transport = mock(OutboundHttpTransport.class);
        var mapper = new ObjectMapper();
        var crypto = new InteractionCryptoService(mapper);
        var consumerKeys = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        var serverKeys = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        var consumer = new YcInteractionConsumer();
        consumer.setTenantId(1L);
        consumer.setConsumerCode("consumer-a");
        consumer.setCryptoSuite("RSA_AES");
        consumer.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(consumerKeys.publicKey()));
        consumer.setCallbackOrigin("https://93.184.216.34");
        var ownKey = new ResolvedInteractionKey(InteractionScopeType.GLOBAL,
                InteractionOwnKeyService.GLOBAL_SCOPE_REF, InteractionCryptoSuite.RSA_AES,
                serverKeys.publicKey(), serverKeys.privateKey(), "fingerprint");
        RuntimeException failure = switch (kind) {
            case "transient" -> new TransientDataAccessResourceException("password=synthetic-db-secret");
            case "unavailable" -> new DataAccessResourceFailureException("database unavailable");
            case "disabled" -> new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "使用方不存在或未启用");
            default -> throw new AssertionError(kind);
        };
        boolean retryable = !kind.equals("disabled");
        if (lookup.equals("consumer")) {
            when(consumers.requireEnabled("consumer-a")).thenThrow(failure).thenReturn(consumer);
            if (retryable && attempts < 3) when(keys.resolve("consumer-a", InteractionCryptoSuite.RSA_AES)).thenReturn(ownKey);
        } else {
            when(consumers.requireEnabled("consumer-a")).thenReturn(consumer);
            when(keys.resolve("consumer-a", InteractionCryptoSuite.RSA_AES)).thenThrow(failure).thenReturn(ownKey);
        }
        when(codec.decrypt("ciphertext")).thenReturn(envelope());
        var actualSender = new HttpEncryptedWebhookCallbackSender(properties, consumers, keys,
                crypto, mapper, new InteractionCallbackTargetPolicy(), transport);
        worker = new CallbackDeliveryWorker(leases, codec, actualSender, logMirror, properties,
                instanceId, Runnable::run, Clock.fixed(NOW, ZoneOffset.UTC));
        try {
            worker.process(claimedDelivery(attempts, 3));
            verifyNoInteractions(transport);
            if (retryable && attempts < 3) {
                verify(leases).requeueOwned(100L, CLAIM_OWNER, NOW.plusSeconds(5), null,
                        "PREPARATION_STORAGE_UNAVAILABLE", "callback preparation storage unavailable", NOW);
                verify(leases, never()).finishDeadLetter(any(), any(), any(), any(), any(), any());
                when(transport.execute(any())).thenReturn(new OutboundHttpTransport.Response(204, ""));
                worker.process(claimedDelivery(attempts + 1, 3));
                verify(transport).execute(any());
                verify(leases).finishDelivered(100L, CLAIM_OWNER, 204, NOW);
            } else {
                if (retryable) verify(leases).finishDeadLetter(100L, CLAIM_OWNER, null,
                        "PREPARATION_STORAGE_UNAVAILABLE", "callback preparation storage unavailable", NOW);
                else verify(leases).finishDeadLetter(eq(100L), eq(CLAIM_OWNER), isNull(),
                        eq("CALLBACK_PREPARATION_FAILED"), anyString(), eq(NOW));
                verify(leases, never()).requeueOwned(any(), any(), any(), any(), any(), any(), any());
            }
        } finally {
            worker.stopClaiming();
        }
    }
}
