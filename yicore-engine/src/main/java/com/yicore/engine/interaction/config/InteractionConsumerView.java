/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.web.JsonLongId;
import lombok.Data;

import java.util.Date;

@Data
public class InteractionConsumerView {

    @JsonLongId
    private Long id;
    private Integer revision;
    private String consumerCode;
    private String consumerName;
    private InteractionCryptoSuite cryptoSuite;
    private String callbackOrigin;
    private String environmentCode;
    private String consumerPublicKey;
    private String consumerKeyFingerprint;
    private Integer enable;
    private java.util.List<String> allowedChainCodes = java.util.List.of();
    private String ownKeySource;
    private Date createTime;
    private Date updateTime;
}
