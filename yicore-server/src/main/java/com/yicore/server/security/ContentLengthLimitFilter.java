/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.web.R;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** 声明长度和实际读取量均受限；超限请求在 JSON 解析前返回 413。 */
public class ContentLengthLimitFilter extends OncePerRequestFilter {

    private final long maxBytes;
    private final ObjectMapper objectMapper;

    public ContentLengthLimitFilter(long maxBytes, ObjectMapper objectMapper) {
        if (maxBytes < 1 || maxBytes > Integer.MAX_VALUE - 1L) {
            throw new IllegalArgumentException("maxBytes must be between 1 and 2147483646");
        }
        this.maxBytes = maxBytes;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String contentLength = request.getHeader("Content-Length");
        if (contentLength != null) {
            long declared = -1;
            try {
                declared = Long.parseLong(contentLength.trim());
            } catch (NumberFormatException malformed) {
                // 非法长度头按无长度处理，交给后续链路
            }
            if (declared > maxBytes) {
                reject(response);
                return;
            }
        }
        byte[] body = request.getInputStream().readNBytes((int) maxBytes + 1);
        if (body.length > maxBytes) {
            reject(response);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override
            public ServletInputStream getInputStream() {
                ByteArrayInputStream input = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override
                    public int read() { return input.read(); }

                    @Override
                    public int read(byte[] bytes, int offset, int length) {
                        return input.read(bytes, offset, length);
                    }

                    @Override
                    public boolean isFinished() { return input.available() == 0; }

                    @Override
                    public boolean isReady() { return true; }

                    @Override
                    public void setReadListener(ReadListener listener) {
                        throw new IllegalStateException("Only synchronous request reads are supported");
                    }
                };
            }

            @Override
            public BufferedReader getReader() {
                Charset encoding = getCharacterEncoding() == null ? StandardCharsets.UTF_8
                        : Charset.forName(getCharacterEncoding());
                return new BufferedReader(new InputStreamReader(getInputStream(), encoding));
            }
        }, response);
    }

    private void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(
                R.fail(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                        "请求体过大（上限 " + maxBytes + " 字节）")));
    }
}
