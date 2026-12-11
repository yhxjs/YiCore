/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.config.InteractionProperties;
import com.yicore.engine.interaction.config.InteractionScopeType;
import com.yicore.engine.interaction.config.ResolvedInteractionKey;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.mapper.YcInteractionNonceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InteractionWebhookServiceTest {

    @Mock
    private InteractionConsumerService consumerService;

    @Mock
    private InteractionOwnKeyService ownKeyService;

    @Mock
    private YcInteractionNonceMapper nonceMapper;

    private InteractionCryptoService crypto;
    private InteractionProperties properties;

    @BeforeEach
    void setUp() {
        crypto = spy(new InteractionCryptoService(new ObjectMapper()));
        properties = new InteractionProperties();
        properties.setAllowedClockSkew(Duration.ofMinutes(5));
        properties.setNonceTtl(Duration.ofMinutes(11));
    }

    @Test
    void productionConstructorIsAutowired() throws Exception {
        Autowired autowired = InteractionWebhookService.class
                .getConstructor(
                        InteractionConsumerService.class,
                        InteractionOwnKeyService.class,
                        YcInteractionNonceMapper.class,
                        InteractionCryptoService.class,
                        InteractionProperties.class)
                .getAnnotation(Autowired.class);

        assertThat(autowired).isNotNull();
    }

    @ParameterizedTest
    @EnumSource(InteractionCryptoSuite.class)
    void authenticatesReservesNonceThenDecrypts(InteractionCryptoSuite suite) {
        Fixture fixture = fixture(suite, true);
        allowNonceReservation();
        InteractionWebhookService service = service();

        AuthenticatedWebhookRequest<YcWebhookExecuteRequest> opened = service.openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class);

        assertThat(opened.body().getChainName()).isEqualTo("order-risk");
        assertThat(opened.body().getParams()).containsEntry("orderId", "O-1");
        assertThat(opened.context().consumerCode()).isEqualTo(fixture.consumerCode());
        assertThat(opened.context().cryptoSuite()).isEqualTo(suite);
        assertThat(opened.context().ownKeyFingerprint()).isEqualTo("server-fingerprint");

        InOrder order = inOrder(consumerService, ownKeyService, crypto, nonceMapper);
        order.verify(consumerService).requireEnabled(fixture.consumerCode());
        order.verify(ownKeyService).resolve(fixture.consumerCode(), suite);
        order.verify(crypto).verifyEnvelope(
                eq(suite), eq(fixture.consumerCode()), eq(fixture.envelope()), any(byte[].class));
        order.verify(nonceMapper).insertNonce(eq(fixture.consumerCode()), anyString(), anyLong());
        order.verify(crypto).decryptVerified(
                eq(suite), eq(fixture.envelope()), any(byte[].class),
                eq(YcWebhookExecuteRequest.class));
    }

    @Test
    void reservesNonceUsingRelativeDatabaseTtl() {
        Fixture fixture = fixture(InteractionCryptoSuite.RSA_AES, true);
        allowNonceReservation();

        service().openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class);

        verify(nonceMapper).insertNonce(
                eq(fixture.consumerCode()), anyString(), eq(660_000_000L));
    }

    @Test
    void rejectsTamperedSignatureBeforeReservingNonce() {
        Fixture fixture = fixture(InteractionCryptoSuite.RSA_AES, true);
        fixture.envelope().setBizData(fixture.envelope().getBizData() + "A");

        assertThatThrownBy(() -> service().openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class))
                .isInstanceOf(InteractionAuthenticationException.class)
                .hasMessage("交互认证失败");

        verify(nonceMapper, never()).insertNonce(anyString(), anyString(), anyLong());
    }

    @Test
    void duplicateNonceIsRejectedBeforeDecrypting() {
        Fixture fixture = fixture(InteractionCryptoSuite.RSA_AES, true);
        when(nonceMapper.insertNonce(anyString(), anyString(), anyLong()))
                .thenThrow(new DuplicateKeyException("duplicate"));

        // nonce 冲突与笼统认证失败区分（I2）：签名有效但 nonce 已消费，
        // 对接方据此生成新 nonce 重试而不是排查签名/密钥。
        assertThatThrownBy(() -> service().openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class))
                .isInstanceOf(InteractionNonceConflictException.class)
                .hasMessage(InteractionNonceConflictException.MESSAGE);

        verify(crypto, never()).decryptVerified(
                any(), any(), any(byte[].class), any());
    }

    @Test
    void decryptFailureStillConsumesNonce() {
        Fixture fixture = fixture(InteractionCryptoSuite.RSA_AES, false);
        allowNonceReservation();

        assertThatThrownBy(() -> service().openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class))
                .isInstanceOf(InteractionAuthenticationException.class)
                .hasMessage("交互认证失败");

        verify(nonceMapper).insertNonce(eq(fixture.consumerCode()), anyString(), anyLong());
    }

    @Test
    void expiredEnvelopeIsRejectedBeforeSignatureAndNonce() {
        Fixture fixture = fixture(InteractionCryptoSuite.RSA_AES, true);
        fixture.envelope().setTimestamp(1L);

        assertThatThrownBy(() -> service().openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class))
                .isInstanceOf(InteractionAuthenticationException.class)
                .hasMessage("交互认证失败");

        verify(crypto, never()).verifyEnvelope(any(), anyString(), any(), any(byte[].class));
        verify(nonceMapper, never()).insertNonce(anyString(), anyString(), anyLong());
    }

    @Test
    void missingConsumerHeaderIsAFormatError() {
        assertThatThrownBy(() -> service().openRequest(
                " ", new InteractionEnvelope(), YcWebhookExecuteRequest.class))
                .isInstanceOf(InteractionFormatException.class)
                .hasMessage("请求格式错误");

        verify(consumerService, never()).requireEnabled(anyString());
    }

    @Test
    void scheduledCleanupDeletesExpiredNonces() throws Exception {
        when(nonceMapper.deleteExpired()).thenReturn(3);

        // cleanupExpiredNonces 本就是公共方法（@Scheduled 入口），直接断言其注解配置
        assertThat(service().cleanupExpiredNonces()).isEqualTo(3);
        Scheduled scheduled = InteractionWebhookService.class
                .getMethod("cleanupExpiredNonces")
                .getAnnotation(Scheduled.class);

        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelayString())
                .isEqualTo("${yicore.interaction.nonce-cleanup-delay-ms:300000}");
        verify(nonceMapper).deleteExpired();
    }

    @Test
    void nonceCleanupDrainsMultipleBatchesAndStopsOnPartialBatch() {
        when(nonceMapper.deleteExpired()).thenReturn(1000, 1000, 37);
        assertThat(service().cleanupExpiredNonces()).isEqualTo(2037);
        verify(nonceMapper, times(3)).deleteExpired();
    }

    @Test
    void nonceCleanupBoundsEachRoundWhileExpiredRowsKeepArriving() {
        when(nonceMapper.deleteExpired()).thenReturn(1000);
        var service = service();
        assertThat(service.cleanupExpiredNonces()).isEqualTo(100_000);
        assertThat(service.cleanupExpiredNonces()).isEqualTo(100_000);
        verify(nonceMapper, times(200)).deleteExpired();
    }

    private InteractionWebhookService service() {
        return new InteractionWebhookService(
                consumerService,
                ownKeyService,
                nonceMapper,
                crypto,
                properties,
                Clock.systemUTC());
    }

    @Test
    void rejectsDatabaseCaseAliasBeforeConsumingNonce() {
        Fixture fixture = fixture(InteractionCryptoSuite.RSA_AES, true);
        YcInteractionConsumer consumer = consumerService.requireEnabled(fixture.consumerCode());
        consumer.setConsumerCode("Settlement");
        // The existing fixture signs the wire value; the database returns its canonical spelling.
        ResolvedInteractionKey key = ownKeyService.resolve(fixture.consumerCode(), InteractionCryptoSuite.RSA_AES);
        org.mockito.Mockito.lenient().when(ownKeyService.resolve(fixture.consumerCode(), InteractionCryptoSuite.RSA_AES))
                .thenReturn(key);
        org.mockito.Mockito.lenient().when(nonceMapper.insertNonce(anyString(), anyString(), anyLong())).thenReturn(1);

        assertThatThrownBy(() -> service().openRequest(
                fixture.consumerCode(), fixture.envelope(), YcWebhookExecuteRequest.class))
                .isInstanceOf(InteractionAuthenticationException.class);
        verify(nonceMapper, never()).insertNonce(anyString(), anyString(), anyLong());
    }

    private Fixture fixture(InteractionCryptoSuite suite, boolean matchingReceiverKey) {
        String consumerCode = "settlement";
        InteractionKeyPair consumerKeys = crypto.generateKeyPair(suite);
        InteractionKeyPair serverKeys = crypto.generateKeyPair(suite);
        InteractionKeyPair receiverKeys = matchingReceiverKey
                ? serverKeys : crypto.generateKeyPair(suite);

        YcInteractionConsumer consumer = new YcInteractionConsumer(); consumer.setTenantId(1L);
        consumer.setConsumerCode(consumerCode);
        consumer.setEnvironmentCode("production");
        consumer.setCryptoSuite(suite.name());
        consumer.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(consumerKeys.publicKey()));
        consumer.setEnable(1);
        when(consumerService.requireEnabled(consumerCode)).thenReturn(consumer);
        when(ownKeyService.resolve(consumerCode, suite)).thenReturn(new ResolvedInteractionKey(
                InteractionScopeType.GLOBAL,
                InteractionOwnKeyService.GLOBAL_SCOPE_REF,
                suite,
                serverKeys.publicKey(),
                serverKeys.privateKey(),
                "server-fingerprint"));
        YcWebhookExecuteRequest businessRequest = new YcWebhookExecuteRequest();
        businessRequest.setChainName("order-risk");
        businessRequest.setParams(Map.of("orderId", "O-1"));
        businessRequest.setAsync(false);
        InteractionEnvelope envelope = crypto.encrypt(
                suite,
                consumerCode,
                businessRequest,
                receiverKeys.publicKey(),
                consumerKeys.privateKey());
        return new Fixture(consumerCode, envelope);
    }

    private void allowNonceReservation() {
        when(nonceMapper.insertNonce(anyString(), anyString(), anyLong())).thenReturn(1);
    }

    private record Fixture(String consumerCode, InteractionEnvelope envelope) {
    }
}
