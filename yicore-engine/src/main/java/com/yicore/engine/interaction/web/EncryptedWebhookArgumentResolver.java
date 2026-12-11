/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.interaction.config.InteractionProperties;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.util.Set;

@Component
public class EncryptedWebhookArgumentResolver implements HandlerMethodArgumentResolver {

    public static final String CONSUMER_CODE_HEADER = "X-YiCore-Consumer-Code";

    private final ObjectMapper objectMapper;
    private final InteractionWebhookService webhookService;
    private final Validator validator;
    private final int maxWebhookRequestBytes;

    public EncryptedWebhookArgumentResolver(
            ObjectMapper objectMapper,
            InteractionWebhookService webhookService,
            Validator validator,
            InteractionProperties properties) {
        this.objectMapper = objectMapper;
        this.webhookService = webhookService;
        this.validator = validator;
        this.maxWebhookRequestBytes = properties.getMaxWebhookRequestBytes();
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(EncryptedBody.class);
    }

    @Override
    public Object resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        if (request == null) {
            throw new InteractionFormatException();
        }
        InteractionEnvelope envelope = readEnvelope(request);
        validate(envelope);

        AuthenticatedWebhookRequest<?> opened = webhookService.openRequest(
                request.getHeader(CONSUMER_CODE_HEADER),
                envelope,
                parameter.getParameterType());
        request.setAttribute(InteractionRequestAttributes.CONTEXT, opened.context());
        validate(opened.body());
        return opened.body();
    }

    private InteractionEnvelope readEnvelope(HttpServletRequest request) {
        long declared = request.getContentLengthLong();
        if (declared > maxWebhookRequestBytes) {
            throw new InteractionPayloadTooLargeException();
        }

        byte[] body;
        try {
            body = request.getInputStream().readNBytes(maxWebhookRequestBytes + 1);
        } catch (Exception exception) {
            throw new InteractionFormatException(exception);
        }
        if (body.length > maxWebhookRequestBytes) {
            throw new InteractionPayloadTooLargeException();
        }
        try {
            return objectMapper.readValue(body, InteractionEnvelope.class);
        } catch (Exception exception) {
            throw new InteractionFormatException(exception);
        }
    }

    private void validate(Object value) {
        Set<ConstraintViolation<Object>> violations = validator.validate(value);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
    }
}
