/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Date;

/**
 * HS256 JWT：claims 含 userId / username / nickName / tokenVersion。
 */
@Service
public class JwtService {

    private static final long MAX_EXPIRE_MS = Duration.ofDays(30).toMillis();

    private final SecretKey key;
    private final long expireMs;

    @Autowired
    public JwtService(
            @Value("${yicore.security.jwt-secret}") String secret,
            @Value("${yicore.security.jwt-expire-ms:86400000}") long expireMs) {
        SecuritySecretValidator.requireStrong("yicore.security.jwt-secret", secret);
        if (expireMs <= 0 || expireMs > MAX_EXPIRE_MS) {
            throw new IllegalStateException(
                    "yicore.security.jwt-expire-ms must be between 1 and "
                            + MAX_EXPIRE_MS + " milliseconds");
        }
        this.key = Keys.hmacShaKeyFor(sha256(secret));
        this.expireMs = expireMs;
    }

    public String createToken(
            Long userId,
            String username,
            String nickName,
            long tokenVersion) {
        if (tokenVersion <= 0) {
            throw new IllegalArgumentException("tokenVersion must be positive");
        }
        long now = System.currentTimeMillis();
        long expiration;
        try {
            expiration = Math.addExact(now, expireMs);
        } catch (ArithmeticException e) {
            throw new IllegalStateException(
                    "yicore.security.jwt-expire-ms produces an invalid expiration timestamp",
                    e);
        }
        return Jwts.builder()
                .claim("userId", userId)
                .claim("username", username)
                .claim("nickName", nickName != null ? nickName : username)
                .claim("tokenVersion", tokenVersion)
                .issuedAt(new Date(now))
                .expiration(new Date(expiration))
                .signWith(key)
                .compact();
    }

    /** 状态探测与保护接口共享签名、有效期及 token_version 判定。 */
    public LoginUser validateToken(String token, AdminTokenValidator adminTokenValidator) {
        LoginUser user = parseToken(token);
        adminTokenValidator.validate(user);
        return user;
    }

    public LoginUser parseToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            LoginUser user = new LoginUser();
            Object id = claims.get("userId");
            if (!(id instanceof Integer || id instanceof Long) || ((Number) id).longValue() <= 0) {
                throw new IllegalArgumentException("invalid userId claim");
            }
            user.setUserId(((Number) id).longValue());
            user.setUserName(claims.get("username", String.class));
            user.setNickName(claims.get("nickName", String.class));
            Object tokenVersion = claims.get("tokenVersion");
            if (!(tokenVersion instanceof Integer || tokenVersion instanceof Long)
                    || ((Number) tokenVersion).longValue() <= 0) {
                throw new IllegalArgumentException("invalid tokenVersion claim");
            }
            user.setTokenVersion(((Number) tokenVersion).longValue());
            return user;
        } catch (Exception e) {
            throw new BizException(BizException.UNAUTHORIZED, "令牌无效或已过期");
        }
    }

    private static byte[] sha256(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
