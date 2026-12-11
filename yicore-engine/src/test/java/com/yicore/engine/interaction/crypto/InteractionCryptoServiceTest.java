/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InteractionCryptoServiceTest {

    private final InteractionCryptoService crypto = new InteractionCryptoService(new ObjectMapper());

    @ParameterizedTest
    @ValueSource(ints = {512, 1024})
    void rejectsWeakRsaPublicKeys(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        KeyPair pair = generator.generateKeyPair();

        assertThatThrownBy(() -> crypto.validatePublicKey(
                InteractionCryptoSuite.RSA_AES, pair.getPublic().getEncoded()))
                .isInstanceOf(InteractionCryptoException.class)
                .hasMessageContaining("2048");
    }

    @ParameterizedTest
    @ValueSource(ints = {512, 1024})
    void rejectsWeakRsaPrivateKeysBeforeSigning(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        KeyPair pair = generator.generateKeyPair();

        assertThatThrownBy(() -> crypto.validateKeyPair(
                InteractionCryptoSuite.RSA_AES,
                pair.getPublic().getEncoded(), pair.getPrivate().getEncoded()))
                .isInstanceOf(InteractionCryptoException.class)
                .hasMessageContaining("2048");
    }

    @ParameterizedTest
    @ValueSource(ints = {2048, 3072})
    void acceptsImportedRsaKeysAndRoundTripsTheirEnvelope(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        KeyPair pair = generator.generateKeyPair();
        byte[] publicKey = pair.getPublic().getEncoded();
        byte[] privateKey = pair.getPrivate().getEncoded();
        crypto.validatePublicKey(InteractionCryptoSuite.RSA_AES, publicKey);
        crypto.validateKeyPair(InteractionCryptoSuite.RSA_AES, publicKey, privateKey);

        InteractionEnvelope envelope = crypto.encrypt(InteractionCryptoSuite.RSA_AES,
                "imported-key", Map.of("ok", true), publicKey, privateKey);

        JsonNode decrypted = crypto.decrypt(InteractionCryptoSuite.RSA_AES,
                "imported-key", envelope, publicKey, privateKey, JsonNode.class);
        assertThat(decrypted.path("ok").asBoolean()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(InteractionCryptoSuite.class)
    void roundTripsEnvelope(InteractionCryptoSuite suite) {
        InteractionKeyPair sender = crypto.generateKeyPair(suite);
        InteractionKeyPair receiver = crypto.generateKeyPair(suite);

        InteractionEnvelope envelope = crypto.encrypt(
                suite,
                "settlement",
                Map.of("orderId", "O-1", "amount", 125),
                receiver.publicKey(),
                sender.privateKey());

        JsonNode decrypted = crypto.decrypt(
                suite,
                "settlement",
                envelope,
                sender.publicKey(),
                receiver.privateKey(),
                JsonNode.class);
        assertThat(decrypted.path("orderId").asText()).isEqualTo("O-1");
        assertThat(decrypted.path("amount").asInt()).isEqualTo(125);
        assertThat(envelope.getNonce()).doesNotContain("=");
        assertThat(Base64.getUrlDecoder().decode(envelope.getNonce())).hasSize(16);
    }

    @Test
    void sm2CiphertextUsesUncompressedC1Prefix() {
        InteractionKeyPair sender = crypto.generateKeyPair(InteractionCryptoSuite.SM2_SM4);
        InteractionKeyPair receiver = crypto.generateKeyPair(InteractionCryptoSuite.SM2_SM4);

        InteractionEnvelope envelope = crypto.encrypt(
                InteractionCryptoSuite.SM2_SM4,
                "settlement",
                Map.of("ok", true),
                receiver.publicKey(),
                sender.privateKey());

        byte[] encryptedKey = Base64.getDecoder().decode(envelope.getEncryptedKey());
        assertThat(encryptedKey).hasSizeGreaterThan(65);
        assertThat(encryptedKey[0]).isEqualTo((byte) 0x04);
    }

    @ParameterizedTest
    @EnumSource(InteractionCryptoSuite.class)
    void rejectsTamperedEnvelopeBeforeDecrypting(InteractionCryptoSuite suite) {
        InteractionKeyPair sender = crypto.generateKeyPair(suite);
        InteractionKeyPair receiver = crypto.generateKeyPair(suite);
        InteractionEnvelope envelope = crypto.encrypt(
                suite,
                "settlement",
                Map.of("orderId", "O-2"),
                receiver.publicKey(),
                sender.privateKey());
        envelope.setBizData(envelope.getBizData() + "A");

        assertThatThrownBy(() -> crypto.decrypt(
                suite,
                "settlement",
                envelope,
                sender.publicKey(),
                receiver.privateKey(),
                JsonNode.class))
                .isInstanceOf(InteractionCryptoException.class);
    }

    @Test
    void canonicalDataUsesFixedLfSeparatedFieldOrder() {
        InteractionEnvelope envelope = new InteractionEnvelope();
        envelope.setVersion("1.0");
        envelope.setTimestamp(1785830000000L);
        envelope.setNonce("nonce");
        envelope.setEncryptedKey("encrypted-key");
        envelope.setIv("iv");
        envelope.setBizData("business-data");
        envelope.setSign("ignored");

        String canonical = new String(
                crypto.canonicalData("settlement", envelope), StandardCharsets.UTF_8);

        assertThat(canonical).isEqualTo("""
                settlement
                1.0
                1785830000000
                nonce
                encrypted-key
                iv
                business-data""");
    }

    @Test
    void rejectsConsumerCodeSubstitution() {
        InteractionKeyPair sender = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        InteractionKeyPair receiver = crypto.generateKeyPair(InteractionCryptoSuite.RSA_AES);
        InteractionEnvelope envelope = crypto.encrypt(
                InteractionCryptoSuite.RSA_AES,
                "consumer-a",
                Map.of("orderId", "O-3"),
                receiver.publicKey(),
                sender.privateKey());

        assertThatThrownBy(() -> crypto.decrypt(
                InteractionCryptoSuite.RSA_AES,
                "consumer-b",
                envelope,
                sender.publicKey(),
                receiver.privateKey(),
                JsonNode.class))
                .isInstanceOf(InteractionCryptoException.class);
    }
}
