/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.service.YcScriptService;
import com.yicore.common.web.R;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.LongStream;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class YcScriptControllerTest {

    private final YcScriptService service = Mockito.mock(YcScriptService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new YcScriptController(service))
            .setControllerAdvice(new InvalidRequestTo400Advice()).build();

    /** server 端 GlobalExceptionHandler 在 server 模块，测试内复刻其 400 映射 */
    @RestControllerAdvice
    static class InvalidRequestTo400Advice {
        @ExceptionHandler(EnginePlatformException.class)
        public ResponseEntity<R<Void>> handle(EnginePlatformException e) {
            HttpStatus status = e.code() == EngineErrorCode.INVALID_REQUEST
                    ? HttpStatus.BAD_REQUEST : HttpStatus.INTERNAL_SERVER_ERROR;
            return ResponseEntity.status(status).body(R.fail(e.getMessage()));
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"abc", "-1", "2"})
    void enableRequiresABinaryQueryParameter(String enable) throws Exception {
        var request = put("/api/engine/script/enable/1");
        if (enable != null) request.param("enable", enable);
        mvc.perform(request).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void enablePassesTheRequestedStateToTheService(int enable) throws Exception {
        mvc.perform(put("/api/engine/script/enable/1").param("enable", Integer.toString(enable)))
                .andExpect(status().isOk());
        verify(service).enable(1L, enable);
    }

    @Test
    void batchDeleteRejectsMoreThan500Ids() throws Exception {
        String ids = String.join(",", LongStream.rangeClosed(1, 501)
                .mapToObj(Long::toString).toList());
        mvc.perform(delete("/api/engine/script/{ids}", ids)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
