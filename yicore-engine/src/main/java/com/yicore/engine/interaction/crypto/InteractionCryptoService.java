/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.jcajce.provider.asymmetric.util.ECUtil;
import org.bouncycastle.jcajce.spec.SM2ParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.interfaces.RSAKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

@Component
public class InteractionCryptoService {

    public static final String VERSION = "1.0";
    public static final byte[] SM2_USER_ID =
            "1234567812345678".getBytes(StandardCharsets.US_ASCII);

    private static final int AES_KEY_BYTES = 32;
    private static final int AES_IV_BYTES = 12;
    private static final int SM4_KEY_BYTES = 16;
    private static final int SM4_IV_BYTES = 16;
    private static final int NONCE_BYTES = 16;
    private static final int GCM_TAG_BITS = 128;
    private static final int MIN_RSA_BITS = 2048;
    private static final OAEPParameterSpec OAEP_SHA_256 = new OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    public InteractionCryptoService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public InteractionKeyPair generateKeyPair(InteractionCryptoSuite suite) {
        try {
            KeyPairGenerator generator;
            if (suite == InteractionCryptoSuite.RSA_AES) {
                generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(MIN_RSA_BITS, secureRandom);
            } else {
                generator = KeyPairGenerator.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME);
                generator.initialize(new ECGenParameterSpec("sm2p256v1"), secureRandom);
            }
            KeyPair keyPair = generator.generateKeyPair();
            return new InteractionKeyPair(
                    keyPair.getPublic().getEncoded(),
                    keyPair.getPrivate().getEncoded());
        } catch (GeneralSecurityException exception) {
            throw new InteractionCryptoException("密钥生成失败", exception);
        }
    }

    public InteractionEnvelope encrypt(
            InteractionCryptoSuite suite,
            String consumerCode,
            Object businessData,
            byte[] receiverPublicKey,
            byte[] senderPrivateKey) {
        requireConsumerCode(consumerCode);
        try {
            byte[] symmetricKey = randomBytes(
                    suite == InteractionCryptoSuite.RSA_AES ? AES_KEY_BYTES : SM4_KEY_BYTES);
            byte[] iv = randomBytes(
                    suite == InteractionCryptoSuite.RSA_AES ? AES_IV_BYTES : SM4_IV_BYTES);
            byte[] plaintext = objectMapper.writeValueAsBytes(businessData);
            byte[] ciphertext = encryptSymmetric(suite, symmetricKey, iv, plaintext);
            byte[] encryptedKey = wrapKey(suite, receiverPublicKey, symmetricKey);

            InteractionEnvelope envelope = new InteractionEnvelope();
            envelope.setVersion(VERSION);
            envelope.setTimestamp(System.currentTimeMillis());
            envelope.setNonce(Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(NONCE_BYTES)));
            envelope.setEncryptedKey(Base64.getEncoder().encodeToString(encryptedKey));
            envelope.setIv(Base64.getEncoder().encodeToString(iv));
            envelope.setBizData(Base64.getEncoder().encodeToString(ciphertext));
            envelope.setSign(Base64.getEncoder().encodeToString(
                    sign(suite, senderPrivateKey, canonicalData(consumerCode, envelope))));
            return envelope;
        } catch (InteractionCryptoException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new InteractionCryptoException("业务数据加密失败", exception);
        }
    }

    public <T> T decrypt(
            InteractionCryptoSuite suite,
            String consumerCode,
            InteractionEnvelope envelope,
            byte[] senderPublicKey,
            byte[] receiverPrivateKey,
            Class<T> targetType) {
        requireConsumerCode(consumerCode);
        if (envelope == null) {
            throw new InteractionCryptoException("加密信封不能为空");
        }
        verifyEnvelope(suite, consumerCode, envelope, senderPublicKey);
        return decryptVerified(suite, envelope, receiverPrivateKey, targetType);
    }

    public void verifyEnvelope(
            InteractionCryptoSuite suite,
            String consumerCode,
            InteractionEnvelope envelope,
            byte[] senderPublicKey) {
        requireConsumerCode(consumerCode);
        if (envelope == null) {
            throw new InteractionCryptoException("加密信封不能为空");
        }
        try {
            byte[] signature = Base64.getDecoder().decode(envelope.getSign());
            if (!verify(suite, senderPublicKey, canonicalData(consumerCode, envelope), signature)) {
                throw new InteractionCryptoException("签名验证失败");
            }
        } catch (InteractionCryptoException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new InteractionCryptoException("签名验证失败", exception);
        }
    }

    public <T> T decryptVerified(
            InteractionCryptoSuite suite,
            InteractionEnvelope envelope,
            byte[] receiverPrivateKey,
            Class<T> targetType) {
        if (envelope == null) {
            throw new InteractionCryptoException("加密信封不能为空");
        }
        try {
            byte[] encryptedKey = Base64.getDecoder().decode(envelope.getEncryptedKey());
            byte[] symmetricKey = unwrapKey(suite, receiverPrivateKey, encryptedKey);
            int expectedKeyBytes = suite == InteractionCryptoSuite.RSA_AES ? AES_KEY_BYTES : SM4_KEY_BYTES;
            if (symmetricKey.length != expectedKeyBytes) {
                throw new InteractionCryptoException("对称密钥长度无效");
            }
            byte[] iv = Base64.getDecoder().decode(envelope.getIv());
            byte[] ciphertext = Base64.getDecoder().decode(envelope.getBizData());
            byte[] plaintext = decryptSymmetric(suite, symmetricKey, iv, ciphertext);
            return objectMapper.readValue(plaintext, targetType);
        } catch (InteractionCryptoException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new InteractionCryptoException("业务数据解密失败", exception);
        }
    }

    public byte[] canonicalData(String consumerCode, InteractionEnvelope envelope) {
        requireConsumerCode(consumerCode);
        if (envelope == null || envelope.getTimestamp() == null) {
            throw new InteractionCryptoException("加密信封字段不完整");
        }
        String canonical = String.join("\n",
                consumerCode,
                value(envelope.getVersion()),
                Long.toString(envelope.getTimestamp()),
                value(envelope.getNonce()),
                value(envelope.getEncryptedKey()),
                value(envelope.getIv()),
                value(envelope.getBizData()));
        return canonical.getBytes(StandardCharsets.UTF_8);
    }

    public boolean verify(
            InteractionCryptoSuite suite,
            byte[] publicKey,
            byte[] data,
            byte[] signatureBytes) {
        try {
            Signature verifier = signature(suite);
            if (suite == InteractionCryptoSuite.SM2_SM4) {
                verifier.setParameter(new SM2ParameterSpec(SM2_USER_ID));
            }
            verifier.initVerify(parsePublicKey(suite, publicKey));
            verifier.update(data);
            return verifier.verify(signatureBytes);
        } catch (GeneralSecurityException exception) {
            throw new InteractionCryptoException("签名验证失败", exception);
        }
    }

    public void validateKeyPair(
            InteractionCryptoSuite suite,
            byte[] publicKey,
            byte[] privateKey) {
        byte[] challenge = randomBytes(32);
        if (!verify(suite, publicKey, challenge, sign(suite, privateKey, challenge))) {
            throw new InteractionCryptoException("公私钥不匹配");
        }
    }

    public void validatePublicKey(InteractionCryptoSuite suite, byte[] publicKey) {
        try {
            parsePublicKey(suite, publicKey);
        } catch (GeneralSecurityException exception) {
            throw new InteractionCryptoException("公钥格式与算法套件不匹配", exception);
        }
    }

    private byte[] sign(InteractionCryptoSuite suite, byte[] privateKey, byte[] data) {
        try {
            Signature signer = signature(suite);
            if (suite == InteractionCryptoSuite.SM2_SM4) {
                signer.setParameter(new SM2ParameterSpec(SM2_USER_ID));
            }
            signer.initSign(parsePrivateKey(suite, privateKey), secureRandom);
            signer.update(data);
            return signer.sign();
        } catch (GeneralSecurityException exception) {
            throw new InteractionCryptoException("签名失败", exception);
        }
    }

    private Signature signature(InteractionCryptoSuite suite) throws GeneralSecurityException {
        return suite == InteractionCryptoSuite.RSA_AES
                ? Signature.getInstance("SHA256withRSA")
                : Signature.getInstance("SM3withSM2", BouncyCastleProvider.PROVIDER_NAME);
    }

    private PublicKey parsePublicKey(InteractionCryptoSuite suite, byte[] encoded)
            throws GeneralSecurityException {
        PublicKey key = keyFactory(suite).generatePublic(new X509EncodedKeySpec(encoded));
        validateRsaStrength(key);
        return key;
    }

    private PrivateKey parsePrivateKey(InteractionCryptoSuite suite, byte[] encoded)
            throws GeneralSecurityException {
        PrivateKey key = keyFactory(suite).generatePrivate(new PKCS8EncodedKeySpec(encoded));
        validateRsaStrength(key);
        return key;
    }

    private static void validateRsaStrength(Key key) {
        if (key instanceof RSAKey rsa && rsa.getModulus().bitLength() < MIN_RSA_BITS) {
            throw new InteractionCryptoException("RSA 密钥长度不能少于 " + MIN_RSA_BITS + " 位");
        }
    }

    private KeyFactory keyFactory(InteractionCryptoSuite suite) throws GeneralSecurityException {
        return suite == InteractionCryptoSuite.RSA_AES
                ? KeyFactory.getInstance("RSA")
                : KeyFactory.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME);
    }

    private byte[] wrapKey(InteractionCryptoSuite suite, byte[] publicKey, byte[] symmetricKey)
            throws Exception {
        PublicKey key = parsePublicKey(suite, publicKey);
        if (suite == InteractionCryptoSuite.RSA_AES) {
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, OAEP_SHA_256, secureRandom);
            return cipher.doFinal(symmetricKey);
        }
        SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
        engine.init(true, new ParametersWithRandom(ECUtil.generatePublicKeyParameter(key), secureRandom));
        byte[] encrypted = engine.processBlock(symmetricKey, 0, symmetricKey.length);
        if (encrypted.length > 0 && encrypted[0] == 0x04) {
            return encrypted;
        }
        byte[] normalized = new byte[encrypted.length + 1];
        normalized[0] = 0x04;
        System.arraycopy(encrypted, 0, normalized, 1, encrypted.length);
        return normalized;
    }

    private byte[] unwrapKey(InteractionCryptoSuite suite, byte[] privateKey, byte[] encryptedKey)
            throws Exception {
        PrivateKey key = parsePrivateKey(suite, privateKey);
        if (suite == InteractionCryptoSuite.RSA_AES) {
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, OAEP_SHA_256);
            return cipher.doFinal(encryptedKey);
        }
        if (encryptedKey.length == 0 || encryptedKey[0] != 0x04) {
            throw new InteractionCryptoException("SM2 C1 必须使用含 0x04 前缀的非压缩点");
        }
        SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
        engine.init(false, ECUtil.generatePrivateKeyParameter(key));
        return engine.processBlock(encryptedKey, 0, encryptedKey.length);
    }

    private byte[] encryptSymmetric(
            InteractionCryptoSuite suite, byte[] key, byte[] iv, byte[] plaintext)
            throws GeneralSecurityException {
        Cipher cipher = symmetricCipher(suite);
        if (suite == InteractionCryptoSuite.RSA_AES) {
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "SM4"), new IvParameterSpec(iv));
        }
        return cipher.doFinal(plaintext);
    }

    private byte[] decryptSymmetric(
            InteractionCryptoSuite suite, byte[] key, byte[] iv, byte[] ciphertext)
            throws GeneralSecurityException {
        int expectedIvBytes = suite == InteractionCryptoSuite.RSA_AES ? AES_IV_BYTES : SM4_IV_BYTES;
        if (iv.length != expectedIvBytes) {
            throw new InteractionCryptoException("IV 长度无效");
        }
        Cipher cipher = symmetricCipher(suite);
        if (suite == InteractionCryptoSuite.RSA_AES) {
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
        } else {
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "SM4"), new IvParameterSpec(iv));
        }
        return cipher.doFinal(ciphertext);
    }

    private Cipher symmetricCipher(InteractionCryptoSuite suite) throws GeneralSecurityException {
        return suite == InteractionCryptoSuite.RSA_AES
                ? Cipher.getInstance("AES/GCM/NoPadding")
                : Cipher.getInstance("SM4/CBC/PKCS7Padding", BouncyCastleProvider.PROVIDER_NAME);
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        secureRandom.nextBytes(bytes);
        return bytes;
    }

    private static void requireConsumerCode(String consumerCode) {
        if (consumerCode == null || consumerCode.isBlank()) {
            throw new InteractionCryptoException("consumerCode 不能为空");
        }
    }

    private static String value(String value) {
        if (value == null || value.isBlank()) {
            throw new InteractionCryptoException("加密信封字段不完整");
        }
        return value;
    }
}
