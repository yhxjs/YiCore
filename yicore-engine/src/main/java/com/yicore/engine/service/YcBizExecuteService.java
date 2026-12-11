/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.vo.YcBizExecuteResultVO;
import com.yicore.engine.interaction.web.WebhookRequestContext;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;

/**
 * 规则链业务执行门面：幂等、同步/异步、回调。
 */
public interface YcBizExecuteService {

    YcBizExecuteResultVO runWebhook(
            YcWebhookExecuteRequest request,
            WebhookRequestContext context);
}
