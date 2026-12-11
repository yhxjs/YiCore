/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.yicore.engine.domain.vo.YcDebugResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.util.Objects;

@Component
public final class AsyncExecutionPayloadCodec {

    private final ObjectMapper objectMapper;
    private final InteractionMasterKeyCipher cipher;

    public AsyncExecutionPayloadCodec(
            ObjectMapper objectMapper,
            InteractionMasterKeyCipher cipher) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
    }

    public String encryptEnvelope(AsyncExecutionEnvelope envelope) {
        return encrypt(Objects.requireNonNull(envelope, "envelope"));
    }

    public AsyncExecutionEnvelope decryptEnvelope(String ciphertext) {
        return decrypt(ciphertext, AsyncExecutionEnvelope.class);
    }

    public String encryptResult(YcDebugResultVO result) {
        return encrypt(Objects.requireNonNull(result, "result"));
    }

    public YcDebugResultVO decryptResult(String ciphertext) {
        return decrypt(ciphertext, YcDebugResultVO.class);
    }

    private String encrypt(Object value) {
        try {
            return cipher.encrypt(objectMapper.writeValueAsBytes(value));
        } catch (EnginePlatformException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new EnginePlatformException(
                    EngineErrorCode.PERSISTENCE_FAILED,
                    "异步任务载荷序列化失败",
                    exception);
        }
    }

    private <T> T decrypt(String ciphertext, Class<T> type) {
        try {
            byte[] plaintext = cipher.decrypt(ciphertext);
            String json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(plaintext))
                    .toString();
            var reader = objectMapper.readerFor(type)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            if (type == YcDebugResultVO.class) {
                reader = reader.with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            }
            T value = reader.readValue(json);
            if (value == null) {
                throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                        "异步任务载荷反序列化失败");
            }
            return value;
        } catch (EnginePlatformException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new EnginePlatformException(
                    EngineErrorCode.PERSISTENCE_FAILED,
                    "异步任务载荷反序列化失败",
                    exception);
        }
    }
}
