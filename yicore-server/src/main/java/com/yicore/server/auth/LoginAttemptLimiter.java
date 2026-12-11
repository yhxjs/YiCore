/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.exception.BizException;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Semaphore;

/** Fixed-window progressive protection for administrator password failures. */
@Component
public final class LoginAttemptLimiter {
    private static final Logger log = LoggerFactory.getLogger(LoginAttemptLimiter.class);
    private static final int DEFAULT_MAX_FAILURES = 5;
    private static final int DEFAULT_ACCOUNT_LOCK_FAILURES = 100;
    private static final Duration DEFAULT_WINDOW = Duration.ofMinutes(15);
    private static final int DEFAULT_MAX_WINDOWS = 10_000;
    private static final int DEFAULT_SOURCE_MAX_REQUESTS = 30;
    private static final Duration DEFAULT_SOURCE_WINDOW = Duration.ofMinutes(1);
    private static final int DEFAULT_MAX_CONCURRENT = 4;
    /** 账号级临时硬锁阈值：跨来源累计失败达到该值，阻断新登录直到窗口到期或解锁。 */
    private final int accountLockFailures;
    private final Duration windowDuration;
    private static final String KEY_PREFIX = "yc:auth:login-protection:";
    private static final String RATE_LIMIT_MESSAGE = "登录尝试过于频繁，请稍后再试";
    private static final String ACCOUNT_LOCK_MESSAGE = "该账号登录失败次数过多，已被临时锁定，请稍后再试或联系管理员解锁";

    public enum RiskLevel {
        NORMAL,
        ELEVATED,
        HIGH
    }

    private final int maxFailures;
    private final LoginFailureStore store;
    private final LoginProtectionMetrics metrics;
    private final LoginFailureStore requestStore;
    private final int sourceMaxRequests;
    private final Semaphore passwordChecks;

    public LoginAttemptLimiter() {
        this(
                DEFAULT_MAX_FAILURES,
                new LocalLoginFailureStore(
                        DEFAULT_WINDOW, DEFAULT_MAX_WINDOWS, Clock.systemUTC(),
                        protectedKeyPrefix()),
                LoginProtectionMetrics.noop());
    }

    @Autowired
    public LoginAttemptLimiter(
            ObjectProvider<RedissonClient> redissonClients,
            LoginProtectionMetrics metrics,
            @Value("${yicore.security.login-protection.max-failures:5}") int maxFailures,
            @Value("${yicore.security.login-protection.window-minutes:15}") long windowMinutes,
            @Value("${yicore.security.login-protection.account-lock-failures:100}") int accountLockFailures,
            @Value("${yicore.security.login-protection.source-max-requests:30}") int sourceMaxRequests,
            @Value("${yicore.security.login-protection.source-window-seconds:60}") long sourceWindowSeconds,
            @Value("${yicore.security.login-protection.max-concurrent:4}") int maxConcurrent) {
        if (maxFailures < 1 || windowMinutes < 1 || accountLockFailures < 1
                || sourceMaxRequests < 1 || sourceWindowSeconds < 1 || maxConcurrent < 1) {
            throw new IllegalArgumentException(
                    "login-protection thresholds must be positive");
        }
        this.maxFailures = maxFailures;
        this.accountLockFailures = accountLockFailures;
        this.windowDuration = Duration.ofMinutes(windowMinutes);
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.sourceMaxRequests = sourceMaxRequests;
        this.passwordChecks = new Semaphore(maxConcurrent);
        Duration sourceWindow = Duration.ofSeconds(sourceWindowSeconds);
        RedissonClient redisson = redissonClients.getIfAvailable();
        if (redisson == null) {
            this.store = new LocalLoginFailureStore(
                    this.windowDuration, DEFAULT_MAX_WINDOWS, Clock.systemUTC(),
                    protectedKeyPrefix());
            this.requestStore = new LocalLoginFailureStore(sourceWindow, DEFAULT_MAX_WINDOWS, Clock.systemUTC());
            log.warn("Redis is disabled; login failure limits are local to this JVM instance");
        } else {
            this.store = new RedisLoginFailureStore(redisson, this.windowDuration);
            this.requestStore = new RedisLoginFailureStore(redisson, sourceWindow);
        }
    }

    LoginAttemptLimiter(
            int maxFailures,
            Duration windowDuration,
            int maxWindows,
            Clock clock) {
        this(
                maxFailures,
                new LocalLoginFailureStore(windowDuration, maxWindows, clock,
                        protectedKeyPrefix()),
                LoginProtectionMetrics.noop(),
                new LocalLoginFailureStore(DEFAULT_SOURCE_WINDOW, maxWindows, clock));
    }

    LoginAttemptLimiter(int maxFailures, LoginFailureStore store) {
        this(maxFailures, store, LoginProtectionMetrics.noop());
    }

    LoginAttemptLimiter(
            int maxFailures,
            LoginFailureStore store,
            LoginProtectionMetrics metrics) {
        this(maxFailures, store, metrics,
                new LocalLoginFailureStore(DEFAULT_SOURCE_WINDOW, DEFAULT_MAX_WINDOWS, Clock.systemUTC()));
    }

    private LoginAttemptLimiter(int maxFailures, LoginFailureStore store,
                                LoginProtectionMetrics metrics, LoginFailureStore requestStore) {
        if (maxFailures < 1) {
            throw new IllegalArgumentException("maxFailures must be positive");
        }
        this.maxFailures = maxFailures;
        this.accountLockFailures = DEFAULT_ACCOUNT_LOCK_FAILURES;
        this.windowDuration = DEFAULT_WINDOW;
        this.store = Objects.requireNonNull(store, "store");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.requestStore = Objects.requireNonNull(requestStore, "requestStore");
        this.sourceMaxRequests = DEFAULT_SOURCE_MAX_REQUESTS;
        this.passwordChecks = new Semaphore(DEFAULT_MAX_CONCURRENT);
    }

    void acquire(LoginAttemptContext attempt) {
        String source = attempt.address().orElse("<unknown>");
        if (requestStore.increment(KEY_PREFIX + "request:address:" + reference(source)) > sourceMaxRequests) {
            throw new BizException(BizException.TOO_MANY_REQUESTS, RATE_LIMIT_MESSAGE);
        }
        if (!passwordChecks.tryAcquire()) {
            throw new BizException(BizException.TOO_MANY_REQUESTS, RATE_LIMIT_MESSAGE);
        }
    }

    /** 自助改密与登录共用实例计算许可；账号预算与登录失败计数使用不同的键。 */
    public void acquirePasswordChange(long userId) {
        if (store.increment(KEY_PREFIX + "password-change:account:" + userId) > maxFailures
                || !passwordChecks.tryAcquire()) {
            throw new BizException(BizException.TOO_MANY_REQUESTS, "密码修改尝试过于频繁，请稍后再试");
        }
    }

    /** 管理员创建/重置密码按操作者计数，防止切换目标账号绕过计算预算。 */
    public void acquirePasswordWrite(long actorId) {
        if (requestStore.increment(KEY_PREFIX + "password-write:actor:" + actorId) > sourceMaxRequests
                || !passwordChecks.tryAcquire()) {
            throw new BizException(BizException.TOO_MANY_REQUESTS, "密码管理操作过于频繁，请稍后再试");
        }
    }

    public void release() {
        passwordChecks.release();
    }

    public void checkAllowed(LoginAttemptContext attempt) {
        Objects.requireNonNull(attempt, "attempt");
        String accountRef = accountReference(attempt.username());
        long generation = currentGeneration(accountRef);
        // 账号级临时硬锁：scope 限流可被 IP 池/不传 device/session 绕过，
        // 账号累计失败达到阈值后阻断，可用 unlock（generation 推进）解除。
        if (store.failures(riskKey(accountRef, generation)) >= accountLockFailures) {
            metrics.blocked(LoginProtectionMetrics.Scope.ACCOUNT);
            throw new BizException(BizException.TOO_MANY_REQUESTS, ACCOUNT_LOCK_MESSAGE);
        }
        for (ScopedKey scope : scopeKeys(attempt, accountRef, generation)) {
            if (store.failures(scope.key()) >= maxFailures) {
                metrics.blocked(scope.scope());
                throw new BizException(BizException.TOO_MANY_REQUESTS, RATE_LIMIT_MESSAGE);
            }
        }
    }

    public RiskLevel onFailure(LoginAttemptContext attempt) {
        Objects.requireNonNull(attempt, "attempt");
        String accountRef = accountReference(attempt.username());
        long generation = currentGeneration(accountRef);
        long accountFailures = store.increment(riskKey(accountRef, generation));
        metrics.failure(LoginProtectionMetrics.Scope.ACCOUNT);
        for (ScopedKey scope : scopeKeys(attempt, accountRef, generation)) {
            store.increment(scope.key());
            metrics.failure(scope.scope());
        }
        RiskLevel risk = riskLevel(accountFailures);
        emitTransition(accountRef, accountFailures, risk);
        return risk;
    }

    public void onSuccess(LoginAttemptContext attempt) {
        Objects.requireNonNull(attempt, "attempt");
        String accountRef = accountReference(attempt.username());
        long generation = currentGeneration(accountRef);
        for (ScopedKey scope : scopeKeys(attempt, accountRef, generation)) {
            store.remove(scope.key());
        }
    }

    public long unlock(String username) {
        String accountRef = accountReference(username);
        return store.advanceGeneration(generationKey(accountRef));
    }

    static String accountReference(String username) {
        return digest(normalizeUsername(username));
    }

    static String reference(String value) {
        return digest(value == null ? "<missing>" : value.trim());
    }

    private RiskLevel riskLevel(long failures) {
        if (failures >= (long) maxFailures * 2) {
            return RiskLevel.HIGH;
        }
        if (failures >= maxFailures) {
            return RiskLevel.ELEVATED;
        }
        return RiskLevel.NORMAL;
    }

    private void emitTransition(
            String accountRef,
            long failures,
            RiskLevel risk) {
        LoginProtectionMetrics.Risk metricRisk;
        if (failures == maxFailures) {
            metricRisk = LoginProtectionMetrics.Risk.ELEVATED;
        } else if (failures == (long) maxFailures * 2) {
            metricRisk = LoginProtectionMetrics.Risk.HIGH;
        } else {
            return;
        }
        metrics.riskTransition(metricRisk);
        log.atWarn()
                .addKeyValue("event", "login_risk_transition")
                .addKeyValue("accountRef", accountRef)
                .addKeyValue("level", risk.name().toLowerCase(Locale.ROOT))
                .addKeyValue("failures", failures)
                .log("Administrator login risk changed");
    }

    private long currentGeneration(String accountRef) {
        return store.generation(generationKey(accountRef));
    }

    private List<ScopedKey> scopeKeys(
            LoginAttemptContext attempt,
            String accountRef,
            long generation) {
        List<ScopedKey> keys = new ArrayList<>(3);
        attempt.address().ifPresent(value -> keys.add(new ScopedKey(
                LoginProtectionMetrics.Scope.ADDRESS,
                scopeKey("address", accountRef, generation, value))));
        attempt.deviceId().ifPresent(value -> keys.add(new ScopedKey(
                LoginProtectionMetrics.Scope.DEVICE,
                scopeKey("device", accountRef, generation, value))));
        attempt.sessionId().ifPresent(value -> keys.add(new ScopedKey(
                LoginProtectionMetrics.Scope.SESSION,
                scopeKey("session", accountRef, generation, value))));
        return keys;
    }

    private static String generationKey(String accountRef) {
        return KEY_PREFIX + "generation:" + accountRef;
    }

    /** 账号级 risk 键前缀：容量淘汰时豁免，防止灌水攻击挤出真实锁定状态。 */
    private static String protectedKeyPrefix() {
        return KEY_PREFIX + "risk:";
    }

    private static String riskKey(String accountRef, long generation) {
        return KEY_PREFIX + "risk:" + accountRef + ':' + generation;
    }

    private static String scopeKey(
            String scope,
            String accountRef,
            long generation,
            String value) {
        return KEY_PREFIX + "scope:" + scope + ':' + accountRef + ':'
                + generation + ':' + digest(value);
    }

    private static String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            return "<blank>";
        }
        return username.trim().toLowerCase(Locale.ROOT);
    }

    private static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private record ScopedKey(LoginProtectionMetrics.Scope scope, String key) {
    }
}
