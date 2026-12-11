/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

public interface YcInteractionNonceMapper {

    @Insert("""
            INSERT INTO yc_interaction_nonce (consumer_code, nonce_hash, expires_at, create_time)
            VALUES (
                #{consumerCode},
                #{nonceHash},
                TIMESTAMPADD(MICROSECOND, #{ttlMicros}, CURRENT_TIMESTAMP(6)),
                CURRENT_TIMESTAMP(6)
            )
            """)
    int insertNonce(
            @Param("consumerCode") String consumerCode,
            @Param("nonceHash") String nonceHash,
            @Param("ttlMicros") long ttlMicros);

    int CLEANUP_BATCH_SIZE = 1000;

    @Delete("DELETE FROM yc_interaction_nonce WHERE expires_at < CURRENT_TIMESTAMP(6) LIMIT " + CLEANUP_BATCH_SIZE)
    int deleteExpired();
}
