/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.crypto;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class InteractionEnvelope {

    @Size(max = 16)
    private String version;
    private Long timestamp;
    @Size(max = 64)
    private String nonce;
    @Size(max = 4096)
    private String encryptedKey;
    @Size(max = 128)
    private String iv;
    @Size(max = 1048576)
    private String bizData;
    @Size(max = 4096)
    private String sign;
}
