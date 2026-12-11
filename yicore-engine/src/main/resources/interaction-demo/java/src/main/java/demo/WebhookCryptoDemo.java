/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package demo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.jcajce.provider.asymmetric.util.ECUtil;
import org.bouncycastle.jcajce.spec.SM2ParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public final class WebhookCryptoDemo {

    private static final String VERSION = "1.0";
    private static final String CONSUMER_CODE = "__CONSUMER_CODE__";
    private static final CryptoSuite CRYPTO_SUITE = CryptoSuite.valueOf("__CRYPTO_SUITE__");
    private static final String YICORE_PUBLIC_KEY_BASE64 = "__YICORE_PUBLIC_KEY_BASE64__";
    private static final byte[] SM2_USER_ID =
            "1234567812345678".getBytes(StandardCharsets.US_ASCII);
    private static final OAEPParameterSpec OAEP_SHA_256 = new OAEPParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private WebhookCryptoDemo() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 2) {
            throw new IllegalArgumentException("参数格式：WebhookCryptoDemo [使用方私钥文件] [业务JSON文件]");
        }
        Path privateKeyPath = args.length >= 1
                ? Path.of(args[0])
                : Path.of("consumer-private-key.pem");
        String businessJson = args.length == 2
                ? Files.readString(Path.of(args[1]), StandardCharsets.UTF_8)
                : defaultBusinessJson();
        String consumerPrivateKey = Files.readString(privateKeyPath, StandardCharsets.UTF_8);
        Envelope envelope = encryptWebhook(businessJson, consumerPrivateKey);

        System.out.println("X-YiCore-Consumer-Code: " + CONSUMER_CODE);
        System.out.println("Content-Type: application/json");
        System.out.println();
        System.out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(envelope));
    }

    public static Envelope encryptWebhook(String businessJson, String consumerPrivateKey)
            throws Exception {
        byte[] symmetricKey = randomBytes(CRYPTO_SUITE == CryptoSuite.RSA_AES ? 32 : 16);
        byte[] iv = randomBytes(CRYPTO_SUITE == CryptoSuite.RSA_AES ? 12 : 16);
        byte[] plaintext = JSON.writeValueAsBytes(JSON.readTree(businessJson));
        byte[] ciphertext = encryptSymmetric(symmetricKey, iv, plaintext);
        byte[] encryptedKey = wrapKey(
                decodePemOrBase64(YICORE_PUBLIC_KEY_BASE64), symmetricKey);

        Envelope unsigned = new Envelope(
                VERSION,
                System.currentTimeMillis(),
                Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(16)),
                Base64.getEncoder().encodeToString(encryptedKey),
                Base64.getEncoder().encodeToString(iv),
                Base64.getEncoder().encodeToString(ciphertext),
                null);
        byte[] signature = sign(
                decodePemOrBase64(consumerPrivateKey), canonicalData(unsigned));
        return new Envelope(
                unsigned.version(),
                unsigned.timestamp(),
                unsigned.nonce(),
                unsigned.encryptedKey(),
                unsigned.iv(),
                unsigned.bizData(),
                Base64.getEncoder().encodeToString(signature));
    }

    private static String defaultBusinessJson() throws Exception {
        ObjectNode request = JSON.createObjectNode();
        request.put("chainName", "replace-with-chain-name");
        request.putObject("params").put("orderId", "demo-order-001");
        request.put("async", false);
        request.put("idempotencyKey", "demo-" + System.currentTimeMillis());
        return JSON.writeValueAsString(request);
    }

    private static byte[] canonicalData(Envelope envelope) {
        String canonical = String.join("\n",
                CONSUMER_CODE,
                envelope.version(),
                Long.toString(envelope.timestamp()),
                envelope.nonce(),
                envelope.encryptedKey(),
                envelope.iv(),
                envelope.bizData());
        return canonical.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sign(byte[] privateKeyBytes, byte[] data) throws Exception {
        Signature signer = CRYPTO_SUITE == CryptoSuite.RSA_AES
                ? Signature.getInstance("SHA256withRSA")
                : Signature.getInstance("SM3withSM2", BouncyCastleProvider.PROVIDER_NAME);
        if (CRYPTO_SUITE == CryptoSuite.SM2_SM4) {
            signer.setParameter(new SM2ParameterSpec(SM2_USER_ID));
        }
        signer.initSign(parsePrivateKey(privateKeyBytes), RANDOM);
        signer.update(data);
        return signer.sign();
    }

    private static byte[] wrapKey(byte[] publicKeyBytes, byte[] symmetricKey) throws Exception {
        PublicKey publicKey = parsePublicKey(publicKeyBytes);
        if (CRYPTO_SUITE == CryptoSuite.RSA_AES) {
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, OAEP_SHA_256, RANDOM);
            return cipher.doFinal(symmetricKey);
        }

        SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
        engine.init(true, new ParametersWithRandom(
                ECUtil.generatePublicKeyParameter(publicKey), RANDOM));
        byte[] encrypted = engine.processBlock(symmetricKey, 0, symmetricKey.length);
        if (encrypted.length > 0 && encrypted[0] == 0x04) {
            return encrypted;
        }
        byte[] normalized = new byte[encrypted.length + 1];
        normalized[0] = 0x04;
        System.arraycopy(encrypted, 0, normalized, 1, encrypted.length);
        return normalized;
    }

    private static byte[] encryptSymmetric(byte[] key, byte[] iv, byte[] plaintext)
            throws Exception {
        if (CRYPTO_SUITE == CryptoSuite.RSA_AES) {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            return cipher.doFinal(plaintext);
        }

        Cipher cipher = Cipher.getInstance(
                "SM4/CBC/PKCS7Padding", BouncyCastleProvider.PROVIDER_NAME);
        cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key, "SM4"),
                new IvParameterSpec(iv));
        return cipher.doFinal(plaintext);
    }

    private static PublicKey parsePublicKey(byte[] encoded) throws Exception {
        return keyFactory().generatePublic(new X509EncodedKeySpec(encoded));
    }

    private static PrivateKey parsePrivateKey(byte[] encoded) throws Exception {
        return keyFactory().generatePrivate(new PKCS8EncodedKeySpec(encoded));
    }

    private static KeyFactory keyFactory() throws Exception {
        return CRYPTO_SUITE == CryptoSuite.RSA_AES
                ? KeyFactory.getInstance("RSA")
                : KeyFactory.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME);
    }

    private static byte[] decodePemOrBase64(String value) {
        String normalized = value.trim()
                .replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(normalized);
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private enum CryptoSuite {
        RSA_AES,
        SM2_SM4
    }

    public record Envelope(
            String version,
            long timestamp,
            String nonce,
            String encryptedKey,
            String iv,
            String bizData,
            String sign) {
    }
}
