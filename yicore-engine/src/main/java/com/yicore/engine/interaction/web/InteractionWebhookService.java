/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.config.InteractionProperties;
import com.yicore.engine.interaction.config.ResolvedInteractionKey;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.mapper.YcInteractionNonceMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

@Service
public class InteractionWebhookService {

    private static final int NONCE_BYTES = 16;
    private static final int MAX_CLEANUP_BATCHES = 100;
    private static final Logger log = LoggerFactory.getLogger(InteractionWebhookService.class);

    private final InteractionConsumerService consumerService;
    private final InteractionOwnKeyService ownKeyService;
    private final YcInteractionNonceMapper nonceMapper;
    private final InteractionCryptoService crypto;
    private final InteractionProperties properties;
    private final Clock clock;

    @Autowired
    public InteractionWebhookService(
            InteractionConsumerService consumerService,
            InteractionOwnKeyService ownKeyService,
            YcInteractionNonceMapper nonceMapper,
            InteractionCryptoService crypto,
            InteractionProperties properties) {
        this(consumerService, ownKeyService, nonceMapper, crypto, properties, Clock.systemUTC());
    }

    InteractionWebhookService(
            InteractionConsumerService consumerService,
            InteractionOwnKeyService ownKeyService,
            YcInteractionNonceMapper nonceMapper,
            InteractionCryptoService crypto,
            InteractionProperties properties,
            Clock clock) {
        this.consumerService = consumerService;
        this.ownKeyService = ownKeyService;
        this.nonceMapper = nonceMapper;
        this.crypto = crypto;
        this.properties = properties;
        this.clock = clock;
    }

    public <T> AuthenticatedWebhookRequest<T> openRequest(
            String consumerCode,
            InteractionEnvelope envelope,
            Class<T> targetType) {
        String normalizedConsumerCode = validateFormat(consumerCode, envelope, targetType);
        YcInteractionConsumer consumer;
        InteractionCryptoSuite suite;
        ResolvedInteractionKey ownKey;
        byte[] consumerPublicKey;
        try {
            consumer = consumerService.requireEnabled(normalizedConsumerCode);
            if (!normalizedConsumerCode.equals(consumer.getConsumerCode())) {
                // MySQL's case-insensitive collation must not create a second business identity.
                throw new InteractionAuthenticationException();
            }
            suite = InteractionCryptoSuite.of(consumer.getCryptoSuite());
            ownKey = ownKeyService.resolve(normalizedConsumerCode, suite);
            consumerPublicKey = InteractionPemCodec.decode(consumer.getConsumerPublicKey());
        } catch (DataAccessException exception) {
            throw new InteractionStorageException("credentials", exception);
        } catch (RuntimeException exception) {
            throw authenticationFailure(exception);
        }

        Instant now = clock.instant();
        validateAuthenticationWindow(envelope, now);
        try {
            crypto.verifyEnvelope(
                    suite, normalizedConsumerCode, envelope, consumerPublicKey);
        } catch (RuntimeException exception) {
            throw authenticationFailure(exception);
        }

        reserveNonce(normalizedConsumerCode, envelope.getNonce());
        T body;
        try {
            body = crypto.decryptVerified(
                    suite, envelope, ownKey.privateKey(), targetType);
        } catch (RuntimeException exception) {
            throw authenticationFailure(exception);
        }

        WebhookRequestContext context = new WebhookRequestContext(
                normalizedConsumerCode,
                suite,
                ownKey.fingerprint(),
                now, consumer.getTenantId(), consumer.getEnvironmentCode());
        return new AuthenticatedWebhookRequest<>(body, context);
    }

    public InteractionEnvelope sealResponse(WebhookRequestContext context, Object body) {
        try {
            YcInteractionConsumer consumer = consumerService.requireEnabled(context.consumerCode());
            if (!java.util.Objects.equals(consumer.getTenantId(), context.tenantId())) throw new InteractionAuthenticationException();
            InteractionCryptoSuite suite = InteractionCryptoSuite.of(consumer.getCryptoSuite());
            if (suite != context.cryptoSuite()) {
                throw new IllegalStateException("consumer crypto suite changed during request");
            }
            ResolvedInteractionKey ownKey = ownKeyService.resolve(context.consumerCode(), suite);
            byte[] consumerPublicKey = InteractionPemCodec.decode(consumer.getConsumerPublicKey());
            return crypto.encrypt(
                    suite,
                    context.consumerCode(),
                    body,
                    consumerPublicKey,
                    ownKey.privateKey());
        } catch (RuntimeException exception) {
            throw new InteractionResponseException(exception);
        }
    }

    @Scheduled(fixedDelayString = "${yicore.interaction.nonce-cleanup-delay-ms:300000}")
    public int cleanupExpiredNonces() {
        int deleted = 0;
        for (int batch = 0; batch < MAX_CLEANUP_BATCHES; batch++) {
            int count = nonceMapper.deleteExpired();
            deleted += count;
            if (count < YcInteractionNonceMapper.CLEANUP_BATCH_SIZE) return deleted;
        }
        log.warn("Interaction nonce cleanup reached its batch budget, deleted={}", deleted);
        return deleted;
    }

    private String validateFormat(
            String consumerCode,
            InteractionEnvelope envelope,
            Class<?> targetType) {
        if (consumerCode == null || consumerCode.isBlank()
                || envelope == null
                || targetType == null
                || envelope.getTimestamp() == null
                || isBlank(envelope.getVersion())
                || isBlank(envelope.getNonce())
                || isBlank(envelope.getEncryptedKey())
                || isBlank(envelope.getIv())
                || isBlank(envelope.getBizData())
                || isBlank(envelope.getSign())) {
            throw new InteractionFormatException();
        }
        try {
            if (Base64.getUrlDecoder().decode(envelope.getNonce()).length != NONCE_BYTES) {
                throw new InteractionFormatException();
            }
        } catch (IllegalArgumentException exception) {
            throw new InteractionFormatException(exception);
        }
        return consumerCode.trim();
    }

    private void validateAuthenticationWindow(InteractionEnvelope envelope, Instant now) {
        try {
            if (!InteractionCryptoService.VERSION.equals(envelope.getVersion())) {
                throw new InteractionAuthenticationException();
            }
            Duration skew = properties.getAllowedClockSkew();
            Instant timestamp = Instant.ofEpochMilli(envelope.getTimestamp());
            if (skew == null || skew.isNegative()
                    || timestamp.isBefore(now.minus(skew))
                    || timestamp.isAfter(now.plus(skew))) {
                throw new InteractionAuthenticationException();
            }
        } catch (InteractionAuthenticationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw authenticationFailure(exception);
        }
    }

    private void reserveNonce(String consumerCode, String nonce) {
        try {
            Duration ttl = properties.getNonceTtl();
            if (ttl == null || ttl.isNegative() || ttl.isZero()) {
                throw new IllegalStateException("nonce ttl must be positive");
            }
            long ttlMicros = Math.max(1L, ttl.toNanos() / 1_000L);
            String nonceHash = sha256(nonce);
            if (nonceMapper.insertNonce(consumerCode, nonceHash, ttlMicros) != 1) {
                throw new IllegalStateException("nonce was not reserved");
            }
        } catch (DuplicateKeyException exception) {
            // 签名已验过，到这里说明 nonce 重复：真实重放，或（密钥轮换窗口内）
            // 同一信封解密失败后的原样重试。单独区分便于对接方定位。
            throw new InteractionNonceConflictException(exception);
        } catch (DataAccessException exception) {
            throw new InteractionStorageException("nonce", exception);
        } catch (RuntimeException exception) {
            throw authenticationFailure(exception);
        }
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static InteractionAuthenticationException authenticationFailure(Throwable cause) {
        return cause instanceof InteractionAuthenticationException authentication
                ? authentication : new InteractionAuthenticationException(cause);
    }
}
