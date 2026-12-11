/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain.dto;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.util.Date;
@Data
public class YcMetricsQueryDTO {

    /** 窗口起点（必填，ISO 8601 且包含 Z 或时区偏移） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private Date startTime;

    /** 窗口终点（必填，ISO 8601 且包含 Z 或时区偏移，左闭右开） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private Date endTime;

    /** 链名（可选，精确匹配） */
    private String chainName;

    private String executeMode;

    /** 逻辑环境：development / test / production；为空时查询全部环境 */
    private String environmentCode;

    /** TopN；默认 10，上限 50 */
    private Integer topN;

    /** 趋势分桶：hour / day（可由窗口自动推断，非法回落默认） */
    private String bucket;

    /** 节点 Top 排序：fail / avgDuration，默认 fail */
    private String orderBy;

    /** 白名单：仅允许 fail / avgDuration，其余回落 fail */
    public String getOrderBySafe() {
        if ("avgDuration".equalsIgnoreCase(orderBy)) {
            return "avgDuration";
        }
        return "fail";
    }
}
