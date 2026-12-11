/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.interaction.domain.YcInteractionOwnKey;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface YcInteractionOwnKeyMapper extends BaseMapper<YcInteractionOwnKey> {
    // A new id identifies each replacement, including re-importing identical key material.
    @Update("""
            UPDATE yc_interaction_own_key
            SET id = #{key.id}, public_key = #{key.publicKey},
                private_key_ciphertext = #{key.privateKeyCiphertext}, key_fingerprint = #{key.keyFingerprint},
                update_by = #{key.updateBy}, update_time = #{key.updateTime}
            WHERE id = #{expectedId} AND scope_type = #{key.scopeType}
                AND scope_ref = #{key.scopeRef} AND crypto_suite = #{key.cryptoSuite}
            """)
    int replaceIfVersion(@Param("key") YcInteractionOwnKey key, @Param("expectedId") Long expectedId);
}
