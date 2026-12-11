/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CallbackDeliveryPayloadCodecTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final CallbackDeliveryPayloadCodec codec = codec(configuredCipher());

    @Test
    void roundTripsEnvelopeWithoutPersistingPlaintext() {
        CallbackDeliveryEnvelope envelope = envelope();

        String ciphertext = codec.encrypt(envelope);

        assertFalse(ciphertext.contains("settlement"));
        assertFalse(ciphertext.contains("trace-42"));
        assertFalse(ciphertext.contains("/result"));
        assertEquals(envelope, codec.decrypt(ciphertext));
    }

    @Test
    void preservesNullBusinessDataInAValidEnvelope() {
        var envelope = envelope();
        envelope.payload().setData(null);

        assertEquals(envelope, codec.decrypt(codec.encrypt(envelope)));
    }

    @Test
    void rejectsTamperedCiphertextAsPersistenceFailure() {
        String ciphertext = codec.encrypt(envelope());
        String[] parts = ciphertext.split("\\.", -1);
        char replacement = parts[3].charAt(0) == 'A' ? 'B' : 'A';
        parts[3] = replacement + parts[3].substring(1);

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> codec.decrypt(String.join(".", parts)));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    @Test
    void missingMasterKeyFailsClosed() {
        CallbackDeliveryPayloadCodec unavailable = codec(
                new InteractionMasterKeyCipher(""));

        EnginePlatformException failure = assertThrows(
                EnginePlatformException.class,
                () -> unavailable.encrypt(envelope()));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    @Test
    void rejectsAuthenticatedNullEnvelope() {
        var cipher = configuredCipher();
        var strictCodec = codec(cipher);
        String ciphertext = cipher.encrypt("null".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        var failure = assertThrows(EnginePlatformException.class, () -> strictCodec.decrypt(ciphertext));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    @Test
    void rejectsAuthenticatedTrailingJson() throws Exception {
        var cipher = configuredCipher();
        var strictCodec = codec(cipher);
        String ciphertext = cipher.encrypt(
                (objectMapper.writeValueAsString(envelope()) + " {}").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        var failure = assertThrows(EnginePlatformException.class, () -> strictCodec.decrypt(ciphertext));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, failure.code());
    }

    private CallbackDeliveryPayloadCodec codec(InteractionMasterKeyCipher cipher) {
        return new CallbackDeliveryPayloadCodec(objectMapper, cipher);
    }

    static CallbackDeliveryEnvelope envelope() {
        CallbackPayload payload = new CallbackPayload();
        payload.setTraceId("trace-42");
        payload.setExecId(42L);
        payload.setChainName("settlement-chain");
        payload.setSuccess(true);
        payload.setStatus("SUCCESS");
        payload.setData(Map.of("receipt", "R-42"));
        WebhookRequestContext context = new WebhookRequestContext(
                "settlement",
                InteractionCryptoSuite.RSA_AES,
                "fingerprint-42",
                Instant.parse("2026-08-05T00:00:00Z"), 1L);
        return new CallbackDeliveryEnvelope(context, "/result", payload);
    }

    private static InteractionMasterKeyCipher configuredCipher() {
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        return new InteractionMasterKeyCipher(
                Base64.getEncoder().encodeToString(key));
    }
}
