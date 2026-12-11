/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.PageResult;
import com.yicore.common.web.R;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.demo.InteractionDemoArchiveService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "交互安全配置")
@RestController
@RequestMapping("/api/engine/interaction-config")
@RequiredArgsConstructor
@RequirePermission("interaction:read")
public class InteractionConfigController {

    private static final String PRIVATE_RESPONSE_CACHE_CONTROL =
            "no-store, no-cache, must-revalidate";

    private final InteractionConsumerService consumerService;
    private final InteractionOwnKeyService keyService;
    private final InteractionDemoArchiveService demoArchiveService;
    private com.yicore.engine.security.ExecutionAdmission admission;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAdmission(com.yicore.engine.security.ExecutionAdmission admission) { this.admission = admission; }

    @GetMapping("/flow-choices")
    @RequirePermission("interaction:manage")
    public R<List<com.yicore.engine.security.ExecutionAdmission.Choice>> flowChoices(@RequestParam(value = "search", required = false) String search) {
        return R.ok(admission.choices(search));
    }

    @Operation(summary = "分页查询交互使用方")
    @GetMapping("/consumers")
    public R<PageResult<InteractionConsumerView>> listConsumers(
            @ParameterObject InteractionConsumerQuery query) {
        return R.ok(consumerService.list(query));
    }

    @Operation(summary = "查询交互使用方详情")
    @GetMapping("/consumers/{id}")
    public R<InteractionConsumerView> getConsumer(@PathVariable("id") Long id) {
        return R.ok(consumerService.get(id));
    }

    @Operation(summary = "新增交互使用方")
    @PostMapping("/consumers")
    @RequirePermission("interaction:manage")
    public R<InteractionConsumerView> createConsumer(
            @RequestBody @Valid InteractionConsumerRequest request) {
        return R.ok(consumerService.create(request));
    }

    @Operation(summary = "修改交互使用方")
    @PutMapping("/consumers/{id}")
    @RequirePermission("interaction:manage")
    public R<InteractionConsumerView> updateConsumer(
            @PathVariable("id") Long id,
            @RequestBody @Valid InteractionConsumerRequest request) {
        return R.ok(consumerService.update(id, request));
    }

    @Operation(summary = "启停交互使用方")
    @PutMapping("/consumers/{id}/enable")
    @RequirePermission("interaction:manage")
    public R<Void> setConsumerEnabled(
            @PathVariable("id") Long id,
            @RequestParam("enable") int enable,
            @RequestParam("revision") Integer revision) {
        consumerService.setEnabled(id, enable, revision);
        return R.ok();
    }

    @Operation(summary = "删除交互使用方")
    @DeleteMapping("/consumers/{id}")
    @RequirePermission("interaction:manage")
    public R<Void> deleteConsumer(@PathVariable("id") Long id) {
        consumerService.delete(id);
        return R.ok();
    }

    @Operation(summary = "下载使用方 Webhook 加密 Demo")
    @GetMapping(value = "/consumers/{id}/demo/{language}", produces = "application/zip")
    @RequirePermission("interaction:manage")
    public ResponseEntity<byte[]> downloadDemo(
            @PathVariable("id") Long id,
            @PathVariable("language") String language) {
        InteractionConsumerView consumer = consumerService.get(id);
        InteractionKeyStatusView ownKey = keyService.effectiveStatus(
                consumer.getConsumerCode(), consumer.getCryptoSuite());
        if (!ownKey.isConfigured() || ownKey.getPublicKeyPem() == null) {
            throw new com.yicore.engine.exception.EnginePlatformException(
                    com.yicore.engine.exception.EngineErrorCode.RESOURCE_NOT_FOUND,
                    "未配置可用于 Demo 的我方公钥");
        }
        String filename = "yicore-webhook-" + consumer.getConsumerCode()
                + "-" + language + ".zip";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(demoArchiveService.create(language, consumer, ownKey.getPublicKeyPem()));
    }

    @Operation(summary = "查询全局交互密钥状态")
    @GetMapping("/keys/global")
    public R<List<InteractionKeyStatusView>> globalKeyStatuses() {
        com.yicore.common.security.TenantGuard.requirePlatform();
        return R.ok(keyService.globalStatuses());
    }

    @Operation(summary = "查询交互密钥状态")
    @GetMapping("/keys/status")
    @org.springframework.transaction.annotation.Transactional
    public R<InteractionKeyStatusView> keyStatus(
            @RequestParam("scopeType") InteractionScopeType scopeType,
            @RequestParam(value = "scopeRef", required = false) String scopeRef,
            @RequestParam("cryptoSuite") InteractionCryptoSuite cryptoSuite) {
        requireKeyScope(scopeType, scopeRef);
        return R.ok(keyService.status(scopeType, scopeRef, cryptoSuite));
    }

    @Operation(summary = "生成我方交互密钥")
    @PostMapping("/keys/generate")
    @RequirePermission("interaction:manage")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<R<InteractionGeneratedKeyView>> generateKey(
            @RequestBody @Valid InteractionKeyRequest request) {
        requireKeyScope(request.getScopeType(), request.getScopeRef());
        return privateKeyResponse(keyService.generate(request));
    }

    @Operation(summary = "导入我方交互密钥")
    @PostMapping("/keys/import")
    @RequirePermission("interaction:manage")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<R<InteractionGeneratedKeyView>> importKey(
            @RequestBody @Valid InteractionKeyRequest request) {
        requireKeyScope(request.getScopeType(), request.getScopeRef());
        return privateKeyResponse(keyService.importKey(request));
    }

    @Operation(summary = "删除指定我方交互密钥")
    @DeleteMapping("/keys")
    @RequirePermission("interaction:manage")
    @org.springframework.transaction.annotation.Transactional
    public R<Void> deleteKey(
            @RequestParam("scopeType") InteractionScopeType scopeType,
            @RequestParam(value = "scopeRef", required = false) String scopeRef,
            @RequestParam("cryptoSuite") InteractionCryptoSuite cryptoSuite,
            @RequestParam(value = "expectedKeyVersion", required = false) String expectedKeyVersion) {
        requireKeyScope(scopeType, scopeRef);
        keyService.delete(scopeType, scopeRef, cryptoSuite, expectedKeyVersion);
        return R.ok();
    }

    private static ResponseEntity<R<InteractionGeneratedKeyView>> privateKeyResponse(
            InteractionGeneratedKeyView key) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_RESPONSE_CACHE_CONTROL)
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(R.ok(key));
    }

    private com.yicore.engine.security.ResourceAccessService access;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAccess(com.yicore.engine.security.ResourceAccessService access) { this.access = access; }
    private void requireKeyScope(InteractionScopeType type, String code) {
        if (type == InteractionScopeType.GLOBAL) com.yicore.common.security.TenantGuard.requirePlatform();
        else access.requireByCode(com.yicore.engine.security.ResourceAccessService.Type.CONSUMER, code, "interaction:manage");
    }
}
