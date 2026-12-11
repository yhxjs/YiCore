/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.yicore.common.exception.BizException;
import com.yicore.common.security.LoginUser;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Date;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-for-hs256-at-least-32-bytes";

    private JwtService jwtService;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(SECRET, 3_600_000L);
    }

    @Test
    void createAndParse_roundTrip() {
        String token = jwtService.createToken(42L, "admin", "管理员", 7L);
        assertNotNull(token);
        assertTrue(token.split("\\.").length == 3);

        LoginUser user = jwtService.parseToken(token);
        assertEquals(42L, user.getUserId());
        assertEquals("admin", user.getUserName());
        assertEquals("管理员", user.getNickName());
        assertEquals(7L, user.getTokenVersion());
    }

    @Test
    void parse_invalidToken_throwsBizException() {
        BizException ex = assertThrows(BizException.class, () -> jwtService.parseToken("not.a.jwt"));
        assertEquals(401, ex.getCode());
    }

    @Test
    void parse_wrongSecret_throws() {
        String token = jwtService.createToken(1L, "u", "u", 1L);
        JwtService other = new JwtService(
                "another-unit-test-secret-for-hs256-at-least-32-bytes",
                3_600_000L);
        assertThrows(BizException.class, () -> other.parseToken(token));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "too-short",
            "change-me-use-long-secret-hs256-key!!"
    })
    void constructorRejectsMissingWeakAndPublishedPlaceholderSecrets(String secret) {
        assertThrows(IllegalStateException.class,
                () -> new JwtService(secret, 3_600_000L));
    }

    @ParameterizedTest
    @ValueSource(longs = {
            0L,
            -1L,
            2_592_000_001L,
            Long.MAX_VALUE
    })
    void constructorRejectsInvalidExpiration(long expireMs) {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new JwtService(SECRET, expireMs));

        assertTrue(ex.getMessage().contains("yicore.security.jwt-expire-ms"));
    }

    @Test
    void constructorAcceptsThirtyDayExpirationBoundary() {
        JwtService service = new JwtService(SECRET, Duration.ofDays(30).toMillis());

        LoginUser user = service.parseToken(service.createToken(42L, "admin", "管理员", 7L));

        assertEquals(42L, user.getUserId());
    }

    private static String signedToken(Object userId, Object tokenVersion) {
        long now = System.currentTimeMillis();
        JwtBuilder builder = Jwts.builder()
                .claim("userId", userId)
                .claim("username", "admin")
                .claim("nickName", "管理员")
                .issuedAt(new Date(now))
                .expiration(new Date(now + 3_600_000L));
        if (tokenVersion != null) {
            builder.claim("tokenVersion", tokenVersion);
        }
        return builder.signWith(Keys.hmacShaKeyFor(sha256(SECRET))).compact();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @ParameterizedTest
    @MethodSource("invalidIdentityClaims")
    void rejectsInvalidIdentityClaims(Object userId, Object tokenVersion) {
        BizException failure = assertThrows(BizException.class,
                () -> jwtService.parseToken(signedToken(userId, tokenVersion)));
        assertEquals(401, failure.getCode());
    }

    private static Stream<Arguments> invalidIdentityClaims() {
        return Stream.of(
                Arguments.of(null, 1L), Arguments.of("42", 1L), Arguments.of(0L, 1L),
                Arguments.of(-1L, 1L), Arguments.of(42.5, 1L),
                Arguments.of(42L, null), Arguments.of(42L, "1"), Arguments.of(42L, 0L),
                Arguments.of(42L, -1L), Arguments.of(42L, 1.5));
    }
}
