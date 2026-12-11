/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.vo.YcComponentVO;

import java.util.List;

public interface YcComponentQueryService {

    /**
     * 返回已注册的运行时 Java 组件
     */
    List<YcComponentVO> list();
}
