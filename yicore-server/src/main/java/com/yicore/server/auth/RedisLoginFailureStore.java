/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

final class RedisLoginFailureStore implements LoginFailureStore {
    private static final String READ_LUA =
            "local value = redis.call('GET', KEYS[1]); "
                    + "if value == false then return 0 end; "
                    + "return tonumber(value);";
    private static final String INCREMENT_LUA =
            "local value = redis.call('INCR', KEYS[1]); "
                    + "if value == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]); end; "
                    + "return value;";
    private static final String ADVANCE_GENERATION_LUA =
            "return redis.call('INCR', KEYS[1]);";

    private final RedissonClient client;
    private final long windowMillis;

    RedisLoginFailureStore(RedissonClient client, Duration windowDuration) {
        this.client = Objects.requireNonNull(client, "client");
        if (windowDuration == null || windowDuration.isZero() || windowDuration.isNegative()) {
            throw new IllegalArgumentException("windowDuration must be positive");
        }
        this.windowMillis = windowDuration.toMillis();
    }

    @Override
    public long failures(String key) {
        return read(key);
    }

    @Override
    public long increment(String key) {
        Long result = client.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                INCREMENT_LUA,
                RScript.ReturnType.INTEGER,
                List.of(key),
                String.valueOf(windowMillis));
        return result == null ? 0 : result;
    }

    @Override
    public void remove(String key) {
        client.getBucket(key, StringCodec.INSTANCE).delete();
    }

    @Override
    public long generation(String key) {
        return read(key);
    }

    @Override
    public long advanceGeneration(String key) {
        Long result = client.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                ADVANCE_GENERATION_LUA,
                RScript.ReturnType.INTEGER,
                List.of(key));
        return result == null ? 0 : result;
    }

    private long read(String key) {
        Long result = client.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_ONLY,
                READ_LUA,
                RScript.ReturnType.INTEGER,
                List.of(key));
        return result == null ? 0 : result;
    }
}
