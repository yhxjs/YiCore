/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import com.yicore.engine.web.JsonLongId;
import lombok.Data;

import java.io.Serializable;

@Data
public class CallbackPayload implements Serializable {

    private static final long serialVersionUID = 1L;

    private String traceId;
    private String chainVersion;
    private String compiledHash;
    @JsonLongId
    private Long execId;
    private String chainName;
    private Boolean success;
    private String status;
    private Long durationMs;
    private String message;
    private Object data;
    private String errorMsg;
    private String idempotencyKey;
}
