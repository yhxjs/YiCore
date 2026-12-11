/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionCryptoException;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionOwnKey;
import com.yicore.engine.interaction.mapper.YcInteractionOwnKeyMapper;
import com.yicore.engine.interaction.mapper.YcInteractionConsumerMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InteractionOwnKeyServiceTest {

    @BeforeAll
    static void initializeTableMetadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                YcInteractionOwnKey.class);
    }

    @Mock
    private YcInteractionOwnKeyMapper mapper;

    @Mock
    private YcInteractionConsumerMapper consumerMapper;

    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private InteractionCryptoService crypto;
    private InteractionMasterKeyCipher masterKeyCipher;
    private InteractionOwnKeyService service;

    @BeforeEach
    void setUp() {
        crypto = new InteractionCryptoService(new com.fasterxml.jackson.databind.ObjectMapper());
        byte[] masterKey = new byte[32];
        new SecureRandom().nextBytes(masterKey);
        masterKeyCipher = new InteractionMasterKeyCipher(
                Base64.getEncoder().encodeToString(masterKey));
        service = new InteractionOwnKeyService(mapper, consumerMapper, crypto, masterKeyCipher, jdbc, new com.fasterxml.jackson.databind.ObjectMapper());
    }

    @Test
    void rejectsGeneratingForAnUnknownConsumerBeforePersisting() {
        InteractionKeyRequest request = keyRequest(InteractionScopeType.CONSUMER, "missing-consumer");

        assertThatThrownBy(() -> service.generate(request))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        error -> assertThat(error.code()).isEqualTo(EngineErrorCode.RESOURCE_NOT_FOUND));
        verify(mapper, never()).insert(any(YcInteractionOwnKey.class));
    }

    @Test
    void generationWithoutAnObservedVersionCannotOverwriteAnExistingKey() {
        when(mapper.selectOne(any())).thenReturn(storedKey(
                InteractionScopeType.GLOBAL, "GLOBAL", InteractionCryptoSuite.RSA_AES));

        assertThatThrownBy(() -> service.generate(keyRequest(InteractionScopeType.GLOBAL, "GLOBAL")))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        error -> assertThat(error.code()).isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));
        verify(mapper, never()).updateById(any(YcInteractionOwnKey.class));
    }

    @Test
    void importWithoutAnObservedVersionCannotOverwriteAnExistingKey() {
        YcInteractionOwnKey existing = storedKey(
                InteractionScopeType.GLOBAL, "GLOBAL", InteractionCryptoSuite.RSA_AES);
        when(mapper.selectOne(any())).thenReturn(existing);
        InteractionKeyRequest request = keyRequest(InteractionScopeType.GLOBAL, "GLOBAL");
        request.setPublicKeyPem(existing.getPublicKey());
        request.setPrivateKeyPem(InteractionPemCodec.privateKeyPem(
                masterKeyCipher.decrypt(existing.getPrivateKeyCiphertext())));

        assertThatThrownBy(() -> service.importKey(request))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        error -> assertThat(error.code()).isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));
        verify(mapper, never()).updateById(any(YcInteractionOwnKey.class));
    }

    @Test
    void deletionWithoutAnObservedVersionCannotRemoveAKey() {
        assertThatThrownBy(() -> service.delete(
                InteractionScopeType.GLOBAL, "GLOBAL", InteractionCryptoSuite.RSA_AES))
                .isInstanceOfSatisfying(EnginePlatformException.class,
                        error -> assertThat(error.code()).isEqualTo(EngineErrorCode.CONCURRENT_MODIFICATION));
        verify(mapper, never()).delete(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
    }

    private static InteractionKeyRequest keyRequest(InteractionScopeType scopeType, String scopeRef) {
        InteractionKeyRequest request = new InteractionKeyRequest();
        request.setScopeType(scopeType);
        request.setScopeRef(scopeRef);
        request.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        return request;
    }

    @Test
    void resolvesDedicatedKeyBeforeGlobalKey() {
        YcInteractionOwnKey dedicated = storedKey(
                InteractionScopeType.CONSUMER, "settlement", InteractionCryptoSuite.RSA_AES);
        when(mapper.selectOne(any())).thenReturn(dedicated);

        ResolvedInteractionKey resolved = service.resolve(
                "settlement", InteractionCryptoSuite.RSA_AES);

        assertThat(resolved.scopeType()).isEqualTo(InteractionScopeType.CONSUMER);
        assertThat(resolved.scopeRef()).isEqualTo("settlement");
        assertThat(resolved.privateKey()).isNotEmpty();
        verify(mapper).selectOne(any());
    }

    @Test
    void fallsBackToGlobalKeyWhenDedicatedKeyIsMissing() {
        YcInteractionOwnKey global = storedKey(
                InteractionScopeType.GLOBAL, "GLOBAL", InteractionCryptoSuite.SM2_SM4);
        when(mapper.selectOne(any())).thenReturn(null, global);

        ResolvedInteractionKey resolved = service.resolve(
                "settlement", InteractionCryptoSuite.SM2_SM4);

        assertThat(resolved.scopeType()).isEqualTo(InteractionScopeType.GLOBAL);
        assertThat(resolved.scopeRef()).isEqualTo("GLOBAL");
    }

    @Test
    void generatedPrivateKeyIsReturnedOnceAndStoredEncrypted() {
        when(mapper.selectOne(any())).thenReturn(null);
        when(mapper.insert(any(YcInteractionOwnKey.class))).thenReturn(1);
        InteractionKeyRequest request = new InteractionKeyRequest();
        request.setScopeType(InteractionScopeType.GLOBAL);
        request.setScopeRef("GLOBAL");
        request.setCryptoSuite(InteractionCryptoSuite.RSA_AES);

        InteractionGeneratedKeyView generated = service.generate(request);

        ArgumentCaptor<YcInteractionOwnKey> captor = ArgumentCaptor.forClass(YcInteractionOwnKey.class);
        verify(mapper).insert(captor.capture());
        YcInteractionOwnKey stored = captor.getValue();
        assertThat(generated.getPrivateKeyPem()).contains("BEGIN PRIVATE KEY");
        assertThat(generated.getPublicKeyPem()).contains("BEGIN PUBLIC KEY");
        assertThat(stored.getPrivateKeyCiphertext()).doesNotContain("PRIVATE KEY");
        assertThat(masterKeyCipher.decrypt(stored.getPrivateKeyCiphertext()))
                .isEqualTo(InteractionPemCodec.decode(generated.getPrivateKeyPem()));
        verify(mapper, never()).updateById(any(YcInteractionOwnKey.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {512, 1024})
    void weakRsaImportIsRejectedBeforePersistence(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        KeyPair pair = generator.generateKeyPair();
        InteractionKeyRequest request = new InteractionKeyRequest();
        request.setScopeType(InteractionScopeType.GLOBAL);
        request.setScopeRef("GLOBAL");
        request.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        request.setPublicKeyPem(InteractionPemCodec.publicKeyPem(pair.getPublic().getEncoded()));
        request.setPrivateKeyPem(InteractionPemCodec.privateKeyPem(pair.getPrivate().getEncoded()));

        assertThatThrownBy(() -> service.importKey(request))
                .isInstanceOf(InteractionCryptoException.class)
                .hasMessageContaining("2048");

        verify(mapper, never()).insert(any(YcInteractionOwnKey.class));
        verify(mapper, never()).updateById(any(YcInteractionOwnKey.class));
    }

    @Test
    void batchResolvesKeySourcesWithoutNPlusOne() {
        YcInteractionOwnKey globalKey = storedKey(
                InteractionScopeType.GLOBAL, "GLOBAL", InteractionCryptoSuite.SM2_SM4);
        YcInteractionOwnKey dedicatedKey = storedKey(
                InteractionScopeType.CONSUMER, "consumer-a", InteractionCryptoSuite.RSA_AES);

        when(mapper.selectList(any())).thenReturn(List.of(globalKey), List.of(dedicatedKey));

        Map<String, String> sources = service.keySources(Map.of(
                "consumer-a", InteractionCryptoSuite.RSA_AES,
                "consumer-b", InteractionCryptoSuite.SM2_SM4,
                "consumer-c", InteractionCryptoSuite.RSA_AES
        ));

        assertThat(sources).containsEntry("consumer-a", "CONSUMER");
        assertThat(sources).containsEntry("consumer-b", "GLOBAL");
        assertThat(sources).containsEntry("consumer-c", "MISSING");

        verify(mapper, never()).selectOne(any());
    }

    private YcInteractionOwnKey storedKey(
            InteractionScopeType scopeType,
            String scopeRef,
            InteractionCryptoSuite suite) {
        InteractionKeyPair pair = crypto.generateKeyPair(suite);
        YcInteractionOwnKey key = new YcInteractionOwnKey();
        key.setId(1L);
        key.setScopeType(scopeType.name());
        key.setScopeRef(scopeRef);
        key.setCryptoSuite(suite.name());
        key.setPublicKey(InteractionPemCodec.publicKeyPem(pair.publicKey()));
        key.setPrivateKeyCiphertext(masterKeyCipher.encrypt(pair.privateKey()));
        key.setKeyFingerprint(InteractionPemCodec.fingerprint(pair.publicKey()));
        return key;
    }
}
