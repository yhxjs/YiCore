/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

@Component
public final class CallbackDeliveryPayloadCodec {

    private final ObjectMapper objectMapper;
    private final InteractionMasterKeyCipher cipher;

    public CallbackDeliveryPayloadCodec(
            ObjectMapper objectMapper,
            InteractionMasterKeyCipher cipher) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
    }

    public String encrypt(CallbackDeliveryEnvelope envelope) {
        try {
            return cipher.encrypt(objectMapper.writeValueAsBytes(
                    Objects.requireNonNull(envelope, "envelope")));
        } catch (Exception failure) {
            throw persistenceFailure("回调交付载荷加密失败", failure);
        }
    }

    public CallbackDeliveryEnvelope decrypt(String ciphertext) {
        try {
            byte[] plaintext = cipher.decrypt(ciphertext);
            String json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(plaintext))
                    .toString();
            return Objects.requireNonNull(objectMapper.readerFor(CallbackDeliveryEnvelope.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(json), "envelope");
        } catch (Exception failure) {
            throw persistenceFailure("回调交付载荷解密失败", failure);
        }
    }

    private static EnginePlatformException persistenceFailure(
            String message,
            Throwable cause) {
        return new EnginePlatformException(
                EngineErrorCode.PERSISTENCE_FAILED,
                message,
                cause);
    }
}
