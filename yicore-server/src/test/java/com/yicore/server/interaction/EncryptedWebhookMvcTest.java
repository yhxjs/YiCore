/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.interaction;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.web.R;
import com.yicore.common.web.TraceIdUtil;
import com.yicore.engine.controller.YcWebhookController;
import com.yicore.engine.domain.vo.YcBizExecuteResultVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.config.InteractionConsumerService;
import com.yicore.engine.interaction.config.InteractionOwnKeyService;
import com.yicore.engine.interaction.config.InteractionProperties;
import com.yicore.engine.interaction.config.InteractionScopeType;
import com.yicore.engine.interaction.config.ResolvedInteractionKey;
import com.yicore.engine.interaction.crypto.InteractionCryptoService;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.crypto.InteractionEnvelope;
import com.yicore.engine.interaction.crypto.InteractionKeyPair;
import com.yicore.engine.interaction.crypto.InteractionPemCodec;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import com.yicore.engine.interaction.mapper.YcInteractionNonceMapper;
import com.yicore.engine.interaction.web.EncryptedWebhookArgumentResolver;
import com.yicore.engine.interaction.web.EncryptedWebhookResponseAdvice;
import com.yicore.engine.interaction.web.InteractionWebhookExceptionHandler;
import com.yicore.engine.interaction.web.InteractionWebhookService;
import com.yicore.engine.interaction.web.YcWebhookExecuteRequest;
import com.yicore.engine.service.YcBizExecuteService;
import com.yicore.server.config.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.validation.Validation;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EncryptedWebhookMvcTest {

    private static final int MAX_WEBHOOK_REQUEST_BYTES = 4096;
    private static final String UNKNOWN_CONTENT_LENGTH_HEADER = "X-Test-Unknown-Content-Length";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InteractionCryptoService crypto = new InteractionCryptoService(objectMapper);
    private final InteractionConsumerService consumerService = mock(InteractionConsumerService.class);
    private final InteractionOwnKeyService ownKeyService = mock(InteractionOwnKeyService.class);
    private final YcInteractionNonceMapper nonceMapper = mock(YcInteractionNonceMapper.class);
    private final YcBizExecuteService bizExecuteService = mock(YcBizExecuteService.class);

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        reset(consumerService, ownKeyService, nonceMapper, bizExecuteService);
        InteractionProperties properties = new InteractionProperties();
        properties.setAllowedClockSkew(Duration.ofMinutes(5));
        properties.setNonceTtl(Duration.ofMinutes(11));
        properties.setMaxWebhookRequestBytes(MAX_WEBHOOK_REQUEST_BYTES);
        InteractionWebhookService webhookService = new InteractionWebhookService(
                consumerService, ownKeyService, nonceMapper, crypto, properties);
        EncryptedWebhookArgumentResolver resolver = new EncryptedWebhookArgumentResolver(
                objectMapper,
                webhookService,
                Validation.buildDefaultValidatorFactory().getValidator(),
                properties);
        mvc = MockMvcBuilders.standaloneSetup(new YcWebhookController(bizExecuteService))
                .setCustomArgumentResolvers(resolver)
                .addFilters((request, response, chain) -> {
                    HttpServletRequest httpRequest = (HttpServletRequest) request;
                    if (!"true".equals(httpRequest.getHeader(UNKNOWN_CONTENT_LENGTH_HEADER))) {
                        chain.doFilter(request, response);
                        return;
                    }
                    chain.doFilter(new HttpServletRequestWrapper(httpRequest) {
                        @Override
                        public int getContentLength() {
                            return -1;
                        }

                        @Override
                        public long getContentLengthLong() {
                            return -1L;
                        }
                    }, response);
                })
                .setControllerAdvice(
                        new InteractionWebhookExceptionHandler(),
                        new GlobalExceptionHandler(),
                        new EncryptedWebhookResponseAdvice(webhookService))
                .build();
    }

    @Test
    void knownContentLengthAboveLimitIsRejectedBeforeExecution() throws Exception {
        mvc.perform(post("/api/webhook/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new byte[MAX_WEBHOOK_REQUEST_BYTES + 1]))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.msg").value("请求体过大"));

        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void unknownContentLengthAboveLimitIsRejectedBeforeExecution() throws Exception {
        mvc.perform(post("/api/webhook/trigger")
                        .header(UNKNOWN_CONTENT_LENGTH_HEADER, "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new byte[MAX_WEBHOOK_REQUEST_BYTES + 1]))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.msg").value("请求体过大"));

        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void oversizedEnvelopeFieldIsRejectedBeforeAuthentication() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        InteractionEnvelope request = client.request(validRequest());
        request.setVersion("v".repeat(17));
        byte[] body = objectMapper.writeValueAsBytes(request);
        assertThat(body).hasSizeLessThanOrEqualTo(MAX_WEBHOOK_REQUEST_BYTES);

        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg")
                        .value(startsWith("请求参数校验失败：version ")));

        verify(consumerService, never()).requireEnabled(anyString());
        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @ParameterizedTest
    @EnumSource(InteractionCryptoSuite.class)
    void validEncryptedRequestGetsVerifiableEncryptedResponse(InteractionCryptoSuite suite)
            throws Exception {
        ClientFixture client = configureClient(suite);
        when(bizExecuteService.runWebhook(any(), any())).thenReturn(successResult());

        MvcResult result = mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(validRequest()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.encryptedKey").isString())
                .andExpect(jsonPath("$.bizData").isString())
                .andReturn();

        R<?> response = client.decryptResponse(result, R.class);
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(((Map<?, ?>) response.getData()).get("status"))
                .isEqualTo(YcBizExecuteResultVO.SUCCESS);
        verify(bizExecuteService).runWebhook(any(YcWebhookExecuteRequest.class), any());
    }

    @Test
    void plaintextBusinessRequestIsRejectedWithoutExecutingRules() throws Exception {
        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", "settlement")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chainName\":\"order-risk\",\"params\":{}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("请求格式错误"));

        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void missingConsumerHeaderIsPlainFormatError() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);

        mvc.perform(post("/api/webhook/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(validRequest()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("请求格式错误"));

        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void tamperedEnvelopeIsPlainAuthenticationError() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        InteractionEnvelope request = client.request(validRequest());
        request.setBizData(request.getBizData() + "A");

        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.msg").value("交互认证失败"));

        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void replayedEnvelopeIsRejectedBeforeSecondExecution() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        AtomicBoolean first = new AtomicBoolean(true);
        when(nonceMapper.insertNonce(anyString(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    if (first.getAndSet(false)) {
                        return 1;
                    }
                    throw new org.springframework.dao.DuplicateKeyException("duplicate");
                });
        when(bizExecuteService.runWebhook(any(), any())).thenReturn(successResult());
        byte[] request = objectMapper.writeValueAsBytes(client.request(validRequest()));

        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk());
        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized())
                // nonce 冲突与笼统认证失败区分：对接方据此生成新 nonce 重试
                .andExpect(jsonPath("$.msg").value(
                        "交互认证失败：nonce 已被使用，同一加密信封不可重放，重试请生成新 nonce"));

        verify(bizExecuteService).runWebhook(any(), any());
    }

    @Test
    void authenticatedValidationErrorIsEncrypted() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        YcWebhookExecuteRequest invalid = validRequest();
        invalid.setChainName(" ");

        MvcResult result = mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(invalid))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.encryptedKey").isString())
                .andReturn();

        R<?> response = client.decryptResponse(result, R.class);
        assertThat(response.getCode()).isEqualTo(400);
        assertThat(response.getMsg()).isEqualTo("请求参数校验失败：chainName 不能为空");
        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void oversizedIdempotencyKeyIsRejectedAfterAuthentication() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        YcWebhookExecuteRequest invalid = validRequest();
        invalid.setIdempotencyKey("a".repeat(129));

        MvcResult result = mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(invalid))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.encryptedKey").isString())
                .andReturn();

        R<?> response = client.decryptResponse(result, R.class);
        assertThat(response.getMsg())
                .startsWith("请求参数校验失败：")
                .contains("idempotencyKey 长度不能超过 128")
                .contains("idempotencyKey 格式非法");
        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void idempotencyKeyWithControlCharactersIsRejectedAfterAuthentication()
            throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        YcWebhookExecuteRequest invalid = validRequest();
        invalid.setIdempotencyKey("order-1\nforged-log-entry");

        MvcResult result = mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(invalid))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.encryptedKey").isString())
                .andReturn();

        R<?> response = client.decryptResponse(result, R.class);
        assertThat(response.getMsg()).isEqualTo("请求参数校验失败：idempotencyKey 格式非法");
        assertThat(response.getMsg()).doesNotContain("forged-log-entry");
        verify(bizExecuteService, never()).runWebhook(any(), any());
    }

    @Test
    void responseEncryptionFailureNeverLeaksBusinessResponse() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        when(ownKeyService.resolve(client.consumerCode(), client.suite()))
                .thenReturn(client.serverKey())
                .thenThrow(new IllegalStateException("key unavailable"));
        when(bizExecuteService.runWebhook(any(), any())).thenReturn(successResult());

        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(validRequest()))))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.msg").value("交互响应失败"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    private ClientFixture configureClient(InteractionCryptoSuite suite) {
        String consumerCode = "settlement";
        InteractionKeyPair consumerKeys = crypto.generateKeyPair(suite);
        InteractionKeyPair serverKeys = crypto.generateKeyPair(suite);
        YcInteractionConsumer consumer = new YcInteractionConsumer(); consumer.setTenantId(1L);
        consumer.setConsumerCode(consumerCode);
        consumer.setEnvironmentCode("production");
        consumer.setCryptoSuite(suite.name());
        consumer.setConsumerPublicKey(InteractionPemCodec.publicKeyPem(consumerKeys.publicKey()));
        consumer.setEnable(1);
        ResolvedInteractionKey serverKey = new ResolvedInteractionKey(
                InteractionScopeType.GLOBAL,
                InteractionOwnKeyService.GLOBAL_SCOPE_REF,
                suite,
                serverKeys.publicKey(),
                serverKeys.privateKey(),
                "server-fingerprint");
        when(consumerService.requireEnabled(consumerCode)).thenReturn(consumer);
        when(ownKeyService.resolve(consumerCode, suite)).thenReturn(serverKey);
        when(nonceMapper.insertNonce(anyString(), anyString(), anyLong())).thenReturn(1);
        return new ClientFixture(consumerCode, suite, consumerKeys, serverKey);
    }

    private static YcWebhookExecuteRequest validRequest() {
        YcWebhookExecuteRequest request = new YcWebhookExecuteRequest();
        request.setChainName("order-risk");
        request.setParams(Map.of("orderId", "O-1"));
        request.setAsync(false);
        return request;
    }

    private static YcBizExecuteResultVO successResult() {
        YcBizExecuteResultVO result = new YcBizExecuteResultVO();
        result.setTraceId("trace-1");
        result.setExecId("1");
        result.setStatus(YcBizExecuteResultVO.SUCCESS);
        result.setSuccess(true);
        return result;
    }

    private final class ClientFixture {
        private final String consumerCode;
        private final InteractionCryptoSuite suite;
        private final InteractionKeyPair consumerKeys;
        private final ResolvedInteractionKey serverKey;

        private ClientFixture(
                String consumerCode,
                InteractionCryptoSuite suite,
                InteractionKeyPair consumerKeys,
                ResolvedInteractionKey serverKey) {
            this.consumerCode = consumerCode;
            this.suite = suite;
            this.consumerKeys = consumerKeys;
            this.serverKey = serverKey;
        }

        String consumerCode() {
            return consumerCode;
        }

        InteractionCryptoSuite suite() {
            return suite;
        }

        ResolvedInteractionKey serverKey() {
            return serverKey;
        }

        InteractionEnvelope request(YcWebhookExecuteRequest request) {
            return crypto.encrypt(
                    suite,
                    consumerCode,
                    request,
                    serverKey.publicKey(),
                    consumerKeys.privateKey());
        }

        <T> T decryptResponse(MvcResult result, Class<T> targetType) throws Exception {
            InteractionEnvelope envelope = objectMapper.readValue(
                    result.getResponse().getContentAsByteArray(), InteractionEnvelope.class);
            return crypto.decrypt(
                    suite,
                    consumerCode,
                    envelope,
                    serverKey.publicKey(),
                    consumerKeys.privateKey(),
                    targetType);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"consumer", "key", "nonce"})
    void storageFailureReturns503WithSafeTraceDiagnostics(String lookup) throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        byte[] request = objectMapper.writeValueAsBytes(client.request(validRequest()));
        var failure = new TransientDataAccessResourceException("password=synthetic-db-secret");
        switch (lookup) {
            case "consumer" -> when(consumerService.requireEnabled(client.consumerCode())).thenThrow(failure);
            case "key" -> when(ownKeyService.resolve(client.consumerCode(), client.suite())).thenThrow(failure);
            case "nonce" -> when(nonceMapper.insertNonce(anyString(), anyString(), anyLong())).thenThrow(failure);
            default -> throw new AssertionError(lookup);
        }
        var logger = (Logger) LoggerFactory.getLogger(InteractionWebhookExceptionHandler.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        MDC.put(TraceIdUtil.TRACE_ID_KEY, "trace-webhook");
        try {
            mvc.perform(post("/api/webhook/trigger")
                            .header("X-YiCore-Consumer-Code", client.consumerCode())
                            .contentType(MediaType.APPLICATION_JSON).content(request))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.msg").value("交互服务暂时不可用"))
                    .andExpect(jsonPath("$.traceId").value("trace-webhook"));

            verify(bizExecuteService, never()).runWebhook(any(), any());
            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getFormattedMessage()).contains("trace-webhook",
                        "TransientDataAccessResourceException").doesNotContain("synthetic-db-secret", "password=");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            TraceIdUtil.clear();
        }
    }

    @Test
    void unknownConsumerReturns401WithoutExecution() throws Exception {
        ClientFixture client = configureClient(InteractionCryptoSuite.RSA_AES);
        when(consumerService.requireEnabled(client.consumerCode())).thenThrow(new EnginePlatformException(
                EngineErrorCode.RESOURCE_NOT_FOUND, "使用方不存在或未启用"));

        mvc.perform(post("/api/webhook/trigger")
                        .header("X-YiCore-Consumer-Code", client.consumerCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(client.request(validRequest()))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.msg").value("交互认证失败"));
        verify(bizExecuteService, never()).runWebhook(any(), any());
    }
}
