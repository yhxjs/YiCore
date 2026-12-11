/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionCryptoException;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AsyncExecutionPayloadCodecTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final AsyncExecutionPayloadCodec codec = codec(configuredCipher());

    @Test
    void roundTripsEnvelopeWithoutPersistingPlaintext() {
        AsyncExecutionEnvelope envelope = envelope();

        String ciphertext = codec.encryptEnvelope(envelope);

        assertFalse(ciphertext.contains("\"orderId\":\"O1\""));
        assertEquals(envelope, codec.decryptEnvelope(ciphertext));
    }

    @Test
    void roundTripsExecutionResultCheckpoint() {
        YcDebugResultVO result = new YcDebugResultVO();
        result.setTraceId("trace-1");
        result.setChainCode("orders");
        result.setChainVersion("5");
        result.setSuccess(true);
        result.setDurationMs(12L);
        result.setMessage("done");
        result.setData(Map.of("receipt", "R1"));

        String ciphertext = codec.encryptResult(result);

        assertFalse(ciphertext.contains("\"receipt\":\"R1\""));
        assertEquals(result, codec.decryptResult(ciphertext));
    }

    @Test
    void preservesNullBusinessDataInAValidResult() {
        var result = new YcDebugResultVO();
        result.setTraceId("trace-null-data");
        result.setSuccess(true);
        result.setData(null);

        assertEquals(result, codec.decryptResult(codec.encryptResult(result)));
    }

    @Test
    void resultRecoveryPreservesExactJsonNumbersWithoutChangingEnvelopeParsing() throws Exception {
        var price = new BigDecimal("0.12345678901234567890123456789");
        var quantity = new BigInteger("123456789012345678901234567890");
        var result = new YcDebugResultVO();
        result.setSuccess(true);
        result.setData(Map.of("price", price, "quantity", quantity));
        var restored = codec.decryptResult(codec.encryptResult(result));
        assertEquals(result.getData(), restored.getData());
        assertEquals(objectMapper.writeValueAsString(result), objectMapper.writeValueAsString(restored));
        assertEquals(Double.class, objectMapper.readValue("{\"ordinary\":0.1}", Map.class).get("ordinary").getClass());
    }

    @Test
    void refusesEncryptionWhenMasterKeyIsMissing() {
        AsyncExecutionPayloadCodec unavailable = codec(new InteractionMasterKeyCipher(""));

        assertThrows(EnginePlatformException.class,
                () -> unavailable.encryptEnvelope(envelope()));
    }

    @Test
    void rejectsTamperedCiphertext() {
        String ciphertext = codec.encryptEnvelope(envelope());
        String[] parts = ciphertext.split("\\.", -1);
        char replacement = parts[3].charAt(0) == 'A' ? 'B' : 'A';
        parts[3] = replacement + parts[3].substring(1);
        String tampered = String.join(".", parts);

        assertThrows(InteractionCryptoException.class,
                () -> codec.decryptEnvelope(tampered));
    }

    @Test
    void rejectsAuthenticatedPlaintextWithMalformedUtf8() throws Exception {
        InteractionMasterKeyCipher cipher = configuredCipher();
        AsyncExecutionPayloadCodec strictCodec = codec(cipher);
        String json = objectMapper.writeValueAsString(envelope());
        byte[] malformed = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        malformed[json.indexOf("orders")] = (byte) 0x80;

        String ciphertext = cipher.encrypt(malformed);

        assertThrows(EnginePlatformException.class,
                () -> strictCodec.decryptEnvelope(ciphertext));
    }

    @Test
    void rejectsAuthenticatedNullEnvelopeAndResult() {
        var cipher = configuredCipher();
        var strictCodec = codec(cipher);
        String ciphertext = cipher.encrypt("null".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        var envelopeFailure = assertThrows(EnginePlatformException.class,
                () -> strictCodec.decryptEnvelope(ciphertext));
        var resultFailure = assertThrows(EnginePlatformException.class,
                () -> strictCodec.decryptResult(ciphertext));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, envelopeFailure.code());
        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, resultFailure.code());
    }

    @Test
    void rejectsAuthenticatedTrailingJsonForEnvelopeAndResult() throws Exception {
        var cipher = configuredCipher();
        var strictCodec = codec(cipher);
        String envelopeCiphertext = cipher.encrypt(
                (objectMapper.writeValueAsString(envelope()) + " {}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String resultCiphertext = cipher.encrypt(
                (objectMapper.writeValueAsString(new YcDebugResultVO()) + " {}").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        var envelopeFailure = assertThrows(EnginePlatformException.class,
                () -> strictCodec.decryptEnvelope(envelopeCiphertext));
        var resultFailure = assertThrows(EnginePlatformException.class,
                () -> strictCodec.decryptResult(resultCiphertext));

        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, envelopeFailure.code());
        assertEquals(EngineErrorCode.PERSISTENCE_FAILED, resultFailure.code());
    }

    private AsyncExecutionPayloadCodec codec(InteractionMasterKeyCipher cipher) {
        return new AsyncExecutionPayloadCodec(objectMapper, cipher);
    }

    private static InteractionMasterKeyCipher configuredCipher() {
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        return new InteractionMasterKeyCipher(Base64.getEncoder().encodeToString(key));
    }

    private static AsyncExecutionEnvelope envelope() {
        return new AsyncExecutionEnvelope(
                "orders",
                Map.of("orderId", "O1"),
                "request-1",
                "webhook:consumer-a:request-1",
                "/callbacks/result",
                "consumer-a",
                InteractionCryptoSuite.RSA_AES,
                "fingerprint-1",
                Instant.parse("2026-08-05T00:00:00Z"), null, null, 1L);
    }
}
