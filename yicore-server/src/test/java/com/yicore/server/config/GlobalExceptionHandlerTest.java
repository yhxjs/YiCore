/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yicore.common.exception.BizException;
import com.yicore.common.web.R;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.interaction.crypto.InteractionCryptoException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.blankOrNullString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new FailureController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void businessConflictUsesHttp409() throws Exception {
        mvc.perform(get("/failure/biz"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    void asyncCapacityExceededUsesHttp429() throws Exception {
        mvc.perform(get("/failure/engine-capacity"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(429));
    }

    @Test
    void unavailableEngineErrorUsesHttp503() throws Exception {
        mvc.perform(get("/failure/engine"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503));
    }

    @Test
    void unknownFailureHidesInternalMessageAndReturnsTraceId() throws Exception {
        mvc.perform(get("/failure/unknown"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.msg").value("操作失败"))
                .andExpect(jsonPath("$.traceId", not(blankOrNullString())))
                .andExpect(content().string(not(org.hamcrest.Matchers.containsString("jdbc-password"))));
    }

    @Test
    void invalidPathVariableUsesHttp400WithoutEchoingInput() throws Exception {
        mvc.perform(get("/failure/id/forged-secret"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.traceId", not(blankOrNullString())))
                .andExpect(content().string(not(org.hamcrest.Matchers.containsString("forged-secret"))));
    }

    @Test
    void unsupportedMethodUsesHttp405AndPreservesAllowHeader() throws Exception {
        mvc.perform(post("/failure/biz"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(header().string("Allow", org.hamcrest.Matchers.containsString("GET")));
    }

    @Test
    void missingRequestParameterUsesSpringHttp400() throws Exception {
        mvc.perform(get("/failure/parameter"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void unsupportedContentTypeUsesSpringHttp415() throws Exception {
        mvc.perform(post("/failure/validate")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("name=ok"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(415));
    }

    @Test
    void springClientErrorPreservesStatusAndHeadersWithoutInternalReason() throws Exception {
        mvc.perform(get("/failure/rate-limit"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(429))
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(content().string(not(org.hamcrest.Matchers.containsString("internal-quota-key"))));
    }

    @Test
    void invalidInteractionKeyIsReportedAsBadRequestWithTheRealReason() throws Exception {
        mvc.perform(get("/failure/crypto"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("公钥格式与算法套件不匹配"));
    }

    @Test
    void unparseableBodyIsSeparatedFromFieldValidation() throws Exception {
        mvc.perform(post("/failure/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{ not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("请求体无法解析，请检查 JSON 格式与字符编码"));
    }

    @Test
    void fieldValidationNamesTheOffendingField() throws Exception {
        mvc.perform(post("/failure/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("请求参数校验失败：name 不能为空"));
    }

    @Test
    void fieldValidationNeverEchoesTheRejectedValue() throws Exception {
        mvc.perform(post("/failure/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ok\",\"code\":\"forged-log-entry\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("请求参数校验失败：code 格式非法"))
                .andExpect(content().string(
                        not(org.hamcrest.Matchers.containsString("forged-log-entry"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PERSISTENCE_FAILED", "UNHANDLED", "500"})
    void internalFailuresLogOneRedactedDiagnosticWithResponseTraceId(String code) {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            GlobalExceptionHandler handler = new GlobalExceptionHandler();
            ResponseEntity<R<Void>> response = switch (code) {
                case "PERSISTENCE_FAILED" -> handler.handleEngine(new EnginePlatformException(
                        EngineErrorCode.PERSISTENCE_FAILED, "insert credential=secret-credential", sqlFailure()));
                case "UNHANDLED" -> handler.handleOther(new IllegalStateException(
                        "jdbc-password=secret-credential", sqlFailure()));
                default -> handler.handleBiz(new BizException(500, "internal failure"));
            };
            assertEquals(1, appender.list.size(), "每次内部异常只记录一次诊断");
            ILoggingEvent event = appender.list.getFirst();
            String diagnostic = event.getFormattedMessage();
            assertNotNull(response.getBody().getTraceId());
            assertTrue(diagnostic.contains("traceId=" + response.getBody().getTraceId()));
            assertTrue(diagnostic.contains("code=" + code));
            if (!code.equals("500")) {
                assertTrue(diagnostic.contains("java.sql.SQLException"));
                assertTrue(diagnostic.contains("JobStore.insert(JobStore.java:42)"));
                assertTrue(diagnostic.contains("sqlState=23000"));
                assertTrue(diagnostic.contains("sqlErrorCode=1062"));
            }
            assertNull(event.getThrowableProxy(), "不能将原始 JDBC throwable 交给日志格式器");
            assertFalse(diagnostic.contains("secret-credential"));
            assertFalse(diagnostic.contains("jdbc-password"));
            assertFalse(diagnostic.contains("SQL VALUES"));
            assertFalse(response.getBody().getMsg().contains("secret-credential"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static SQLException sqlFailure() {
        SQLException cause = new SQLException("SQL VALUES ('secret-credential') jdbc-password=secret-credential",
                "23000", 1062);
        cause.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("com.yicore.persistence.JobStore", "insert", "JobStore.java", 42)
        });
        return cause;
    }

    @RestController
    private static final class FailureController {
        @GetMapping("/failure/biz")
        void biz() {
            throw new BizException(409, "资源冲突");
        }

        @GetMapping("/failure/engine")
        void engine() {
            throw new EnginePlatformException(
                    EngineErrorCode.REGISTRY_UNAVAILABLE, "registry unavailable");
        }

        @GetMapping("/failure/engine-capacity")
        void engineCapacity() {
            throw new EnginePlatformException(
                    EngineErrorCode.EXECUTION_CAPACITY_EXCEEDED, "异步任务积压已达到受理上限，请稍后重试");
        }

        @GetMapping("/failure/crypto")
        void crypto() {
            throw new InteractionCryptoException("公钥格式与算法套件不匹配");
        }

        @GetMapping("/failure/id/{id}")
        void id(@PathVariable("id") Long id) {
        }

        @GetMapping("/failure/parameter")
        void parameter(@RequestParam("count") Integer count) {
        }

        @GetMapping("/failure/rate-limit")
        void rateLimit() {
            ResponseStatusException failure = new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "internal-quota-key") {
                @Override
                public org.springframework.http.HttpHeaders getHeaders() {
                    org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
                    headers.set("Retry-After", "30");
                    return headers;
                }
            };
            throw failure;
        }

        @PostMapping("/failure/validate")
        void validate(@RequestBody @Valid Payload payload) {
        }

        @GetMapping("/failure/unknown")
        void unknown() {
            throw new IllegalStateException("jdbc-password=secret");
        }
    }

    private record Payload(
            @NotBlank(message = "name 不能为空") String name,
            @Pattern(regexp = "[a-z]*", message = "code 格式非法") String code) {
    }
}
