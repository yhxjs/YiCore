/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice
public class EncryptedWebhookResponseAdvice implements ResponseBodyAdvice<Object> {

    private final InteractionWebhookService webhookService;

    public EncryptedWebhookResponseAdvice(InteractionWebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @Override
    public boolean supports(
            MethodParameter returnType,
            Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType selectedContentType,
            Class<? extends HttpMessageConverter<?>> selectedConverterType,
            ServerHttpRequest request,
            ServerHttpResponse response) {
        if (!(request instanceof ServletServerHttpRequest servletRequest)) {
            return body;
        }
        HttpServletRequest httpRequest = servletRequest.getServletRequest();
        Object value = httpRequest.getAttribute(InteractionRequestAttributes.CONTEXT);
        if (!(value instanceof WebhookRequestContext context)) {
            return body;
        }
        try {
            return webhookService.sealResponse(context, body);
        } catch (RuntimeException exception) {
            httpRequest.removeAttribute(InteractionRequestAttributes.CONTEXT);
            throw new InteractionResponseException(exception);
        }
    }
}
