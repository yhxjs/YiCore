/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.yicore.common.web.PageResult;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.interaction.callback.InteractionCallbackTargetPolicy;
import com.yicore.engine.interaction.crypto.InteractionCryptoException;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.mapper.YcInteractionConsumerMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.security.KeyPairGenerator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InteractionConsumerServiceTest {

    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                YcInteractionConsumer.class);
    }

    @Mock
    private YcInteractionConsumerMapper mapper;

    @Mock
    private InteractionOwnKeyService ownKeyService;

    @Mock
    private InteractionCallbackTargetPolicy callbackTargetPolicy;

    private InteractionCryptoService crypto;
    private InteractionConsumerService service;

    @BeforeEach
    void setUp() {
        crypto = new InteractionCryptoService(new com.fasterxml.jackson.databind.ObjectMapper());
        service = new InteractionConsumerService(
                mapper, ownKeyService, crypto, callbackTargetPolicy);
        service.setAccess(com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        service.setAdmission(org.mockito.Mockito.mock(com.yicore.engine.security.ExecutionAdmission.class, invocation -> "flowTenant".equals(invocation.getMethod().getName()) ? 1L : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
    }

    @Test
    void createsConsumerWithNormalizedOriginAndPublicKey() {
        when(mapper.selectCount(any())).thenReturn(0L);
        InteractionConsumerRequest request = validRequest("settlement");

        InteractionConsumerView created = service.create(request);

        ArgumentCaptor<YcInteractionConsumer> captor =
                ArgumentCaptor.forClass(YcInteractionConsumer.class);
        verify(mapper).insert(captor.capture());
        YcInteractionConsumer stored = captor.getValue();
        assertThat(stored.getConsumerCode()).isEqualTo("settlement");
        assertThat(stored.getCallbackOrigin()).isEqualTo("https://api.example.com:8443");
        assertThat(stored.getConsumerPublicKey()).contains("BEGIN PUBLIC KEY");
        assertThat(stored.getConsumerKeyFingerprint()).hasSize(64);
        assertThat(created.getConsumerCode()).isEqualTo("settlement");
    }

    @ParameterizedTest
    @ValueSource(ints = {512, 1024})
    void weakRsaConsumerKeyIsRejectedBeforePersistence(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        InteractionConsumerRequest request = validRequest("weak-key");
        request.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(
                generator.generateKeyPair().getPublic().getEncoded()));

        assertThatThrownBy(() -> service.create(request))
                .isInstanceOf(InteractionCryptoException.class)
                .hasMessageContaining("2048");

        verify(mapper, never()).insert(any(YcInteractionConsumer.class));
    }

    @Test
    void deletedConsumerCodeCannotBeReused() {
        when(mapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service.create(validRequest("reserved-code")))
                .isInstanceOf(EnginePlatformException.class)
                .hasMessageContaining("已存在");
    }

    @Test
    void consumerCodeCannotBeChangedAfterCreation() {
        YcInteractionConsumer existing = new YcInteractionConsumer(); existing.setTenantId(1L);
        existing.setId(9L);
        existing.setConsumerCode("original-code");
        existing.setDelFlag("0");
        when(mapper.selectById(9L)).thenReturn(existing);

        assertThatThrownBy(() -> service.update(9L, validRequest("changed-code")))
                .isInstanceOf(EnginePlatformException.class)
                .hasMessageContaining("创建后不可修改");
    }

    @Test
    void listResolvesKeySourcesInBatchWithoutPerConsumerQuery() {
        YcInteractionConsumer c1 = new YcInteractionConsumer(); c1.setTenantId(1L);
        c1.setId(1L);
        c1.setConsumerCode("c1");
        c1.setCryptoSuite(InteractionCryptoSuite.RSA_AES.name());
        c1.setConsumerName("Consumer 1");

        YcInteractionConsumer c2 = new YcInteractionConsumer(); c2.setTenantId(1L);
        c2.setId(2L);
        c2.setConsumerCode("c2");
        c2.setCryptoSuite(InteractionCryptoSuite.SM2_SM4.name());
        c2.setConsumerName("Consumer 2");

        Page<YcInteractionConsumer> page = new Page<>(1, 10);
        page.setRecords(List.of(c1, c2));
        page.setTotal(2);

        when(mapper.selectPage(any(), any())).thenReturn(page);
        when(ownKeyService.keySources(any())).thenReturn(Map.of(
                "c1", "CONSUMER",
                "c2", "GLOBAL"
        ));

        PageResult<InteractionConsumerView> result = service.list(new InteractionConsumerQuery());

        assertThat(result.getList()).hasSize(2);
        assertThat(result.getList().get(0).getOwnKeySource()).isEqualTo("CONSUMER");
        assertThat(result.getList().get(1).getOwnKeySource()).isEqualTo("GLOBAL");

        verify(ownKeyService).keySources(any());
        verify(ownKeyService, never()).keySource(any(), any());
    }

    private InteractionConsumerRequest validRequest(String consumerCode) {
        InteractionKeyPair keyPair = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        InteractionConsumerRequest request = new InteractionConsumerRequest();
        request.setConsumerCode(consumerCode);
        request.setConsumerName("结算平台");
        request.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        request.setCallbackOrigin("HTTPS://API.Example.COM:8443/");
        request.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(keyPair.publicKey()));
        request.setEnable(1);
        request.setRevision(0);
        when(callbackTargetPolicy.validateAndNormalizeOrigin(request.getCallbackOrigin()))
                .thenReturn("https://api.example.com:8443");
        return request;
    }

    @Test
    void staleFormCannotReenableAConsumer() {
        YcInteractionConsumer existing = new YcInteractionConsumer(); existing.setTenantId(1L);
        existing.setId(9L);
        existing.setConsumerCode("original-code");
        existing.setCryptoSuite(InteractionCryptoSuite.RSA_AES.name());
        existing.setEnable(0);
        existing.setRevision(1);
        existing.setDelFlag("0");
        when(mapper.selectById(9L)).thenReturn(existing);

        assertThatThrownBy(() -> service.update(9L, validRequest("original-code")))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));

        assertThat(existing.getEnable()).isZero();
        verify(mapper, never()).updateById(any(YcInteractionConsumer.class));
        verify(mapper, never()).update(any(), any());
    }

    @Test
    void enableAdvancesRevisionAndUsesCompareAndSet() {
        YcInteractionConsumer existing = new YcInteractionConsumer(); existing.setTenantId(1L);
        existing.setId(9L);
        existing.setRevision(0);
        existing.setDelFlag("0");
        when(mapper.selectById(9L)).thenReturn(existing);
        when(mapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        service.setEnabled(9L, 0, 0);

        ArgumentCaptor<LambdaUpdateWrapper<YcInteractionConsumer>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet()).contains("revision=");
        assertThat(captor.getValue().getSqlSegment()).contains("revision =");
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(0, 1);
    }

    @Test
    void concurrentEnableReturnsConflictWhenCompareAndSetLoses() {
        YcInteractionConsumer existing = new YcInteractionConsumer(); existing.setTenantId(1L);
        existing.setId(9L);
        existing.setRevision(0);
        existing.setDelFlag("0");
        when(mapper.selectById(9L)).thenReturn(existing);

        assertThatThrownBy(() -> service.setEnabled(9L, 0, 0))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));
    }
}
