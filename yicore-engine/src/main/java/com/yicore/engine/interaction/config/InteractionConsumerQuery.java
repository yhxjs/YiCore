/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.common.web.PageQuery;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
public class InteractionConsumerQuery extends PageQuery {

    private String consumerCode;
    private String consumerName;
    private InteractionCryptoSuite cryptoSuite;
    private Integer enable;
}
