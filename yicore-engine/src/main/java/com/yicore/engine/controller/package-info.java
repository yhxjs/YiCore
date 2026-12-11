/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
/**
 * 引擎 HTTP 端点按 API 前缀分为两个平面：
 * <ul>
 *   <li>创作面 {@code /api/engine/*}：创作、版本、发布、治理；</li>
 *   <li>执行面 {@code /api/*}：{@code /api/webhook}、{@code /api/execution-jobs}、
 *       {@code /api/callback-deliveries}，供外部系统回调与任务领取。</li>
 * </ul>
 * 新增执行面端点应放在 {@code /api/*} 平面，不要收进 {@code /api/engine}。
 */
package com.yicore.engine.controller;
