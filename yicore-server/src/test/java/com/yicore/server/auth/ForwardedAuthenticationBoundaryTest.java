/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.server.config.GlobalExceptionHandler;
import com.yicore.common.exception.BizException;
import com.yicore.server.security.AdminTokenValidator;
import com.yicore.server.security.JwtService;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jetty.autoconfigure.servlet.JettyServletWebServerAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ForwardedAuthenticationBoundaryTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "''|203.0.113.10|198.51.100.77|for=198.51.100.77;proto=https|203.0.113.10|false|https|false",
            "10.0.0.0/8|10.0.0.5|203.0.113.10|for=198.51.100.77;proto=http|203.0.113.10|true|https|false",
            "10.0.0.0/8|10.0.0.5|198.51.100.77, 203.0.113.10, 10.0.0.6|for=192.0.2.3;proto=http|203.0.113.10|true|https|false",
            "10.0.0.0/8|203.0.113.10|198.51.100.77|for=198.51.100.77;proto=https|203.0.113.10|false|https|false",
            "10.0.0.0/8|10.0.0.5|203.0.113.10|for=198.51.100.77;proto=https|203.0.113.10|false|http|false",
            "10.0.0.0/8|10.0.0.5|203.0.113.10|for=198.51.100.77;proto=https|203.0.113.10|false|https, http|false",
            "10.0.0.0/8|10.0.0.5|203.0.113.10|for=198.51.100.77;proto=https|203.0.113.10|false|https;http|false",
            "''|203.0.113.10|198.51.100.77|for=198.51.100.77;proto=http|203.0.113.10|true|http|true"
    })
    void actualBootFiltersKeepPeerForLimiterAndTrustProtoOnlyFromConfiguredProxy(
            String trusted, String peer, String forwardedFor, String forwarded,
            String expectedAddress, boolean expectedSecure, String protocol, boolean nativeTls) throws Exception {
        Map<String, Object> yaml;
        try (InputStream input = getClass().getResourceAsStream("/application.yml")) {
            yaml = new Yaml().load(input);
        }
        Object strategy = ((Map<?, ?>) yaml.get("server")).get("forward-headers-strategy");
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JettyServletWebServerAutoConfiguration.class))
                .withUserConfiguration(AuthenticationConfiguration.class)
                .withPropertyValues("server.forward-headers-strategy=" + strategy,
                        "yicore.security.trusted-proxies=" + trusted)
                .run(context -> {
                    var filters = new LinkedHashSet<Filter>(context.getBeansOfType(Filter.class).values());
                    context.getBeansOfType(FilterRegistrationBean.class).values()
                            .forEach(registration -> filters.add(registration.getFilter()));
                    var ordered = new ArrayList<>(filters);
                    AnnotationAwareOrderComparator.sort(ordered);
                    MockMvc mvc = MockMvcBuilders.standaloneSetup(context.getBean(AuthController.class))
                            .setControllerAdvice(new GlobalExceptionHandler())
                            .addFilters(ordered.toArray(Filter[]::new)).build();
                    var login = mvc.perform(post("/api/auth/login").with(request -> {
                                request.setRemoteAddr(peer);
                                request.setSecure(nativeTls);
                                return request;
                            }).header("X-Forwarded-For", forwardedFor)
                            .header("Forwarded", forwarded)
                            .header("X-Forwarded-Proto", (Object[]) protocol.split(";"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"admin\",\"password\":\"correct\"}"))
                            .andExpect(status().isOk());
                    ArgumentCaptor<LoginAttemptContext> attempt = ArgumentCaptor.forClass(LoginAttemptContext.class);
                    verify(context.getBean(LoginAttemptLimiter.class)).checkAllowed(attempt.capture());
                    assertEquals(expectedAddress, attempt.getValue().address().orElseThrow());
                    login.andExpect(cookie().secure("yicore_token", expectedSecure));
                    mvc.perform(post("/api/auth/logout").with(request -> {
                                request.setRemoteAddr(peer);
                                request.setSecure(nativeTls);
                                return request;
                            }).header("Forwarded", forwarded)
                            .header("X-Forwarded-Proto", (Object[]) protocol.split(";")))
                            .andExpect(status().isOk())
                            .andExpect(cookie().secure("yicore_token", expectedSecure));
                    mvc.perform(get("/api/auth/status").with(request -> {
                                request.setRemoteAddr(peer);
                                request.setSecure(nativeTls);
                                return request;
                            }).header("Forwarded", forwarded)
                            .header("X-Forwarded-Proto", (Object[]) protocol.split(";"))
                            .cookie(new Cookie("yicore_token", "invalid-token")))
                            .andExpect(status().isOk())
                            .andExpect(cookie().maxAge("yicore_token", 0))
                            .andExpect(cookie().secure("yicore_token", expectedSecure));
                });
    }

    @Test
    void everyNginxUpstreamOverwritesOrClearsClientForwardingHeaders() throws Exception {
        Path repository = Path.of("").toAbsolutePath();
        while (!Files.exists(repository.resolve("docker/ui/nginx.conf"))) {
            repository = repository.getParent();
        }
        String nginx = Files.readString(repository.resolve("docker/ui/nginx.conf"));
        for (String location : nginx.split("location ")) {
            if (!location.contains("proxy_pass ")) continue;
            assertTrue(location.contains("proxy_set_header Forwarded \"\";"));
            assertTrue(location.contains("proxy_set_header X-Forwarded-For $remote_addr;"));
            assertTrue(location.contains("proxy_set_header X-Forwarded-Proto $scheme;"));
            assertTrue(location.contains("proxy_set_header X-Forwarded-Host \"\";"));
            assertTrue(location.contains("proxy_set_header X-Forwarded-Port \"\";"));
            assertTrue(location.contains("proxy_set_header X-Forwarded-Prefix \"\";"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = TrustedProxyClientAddressResolver.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*TrustedProxyRequestFilter"))
    static class AuthenticationConfiguration {
        @Bean
        TrustedProxyClientAddressResolver resolver(org.springframework.core.env.Environment environment) {
            return new TrustedProxyClientAddressResolver(environment.getProperty("yicore.security.trusted-proxies", ""));
        }

        @Bean
        LoginAttemptLimiter limiter() {
            return spy(new LoginAttemptLimiter());
        }

        @Bean
        AuthController controller(LoginAttemptLimiter limiter, TrustedProxyClientAddressResolver resolver) {
            AuthService auth = mock(AuthService.class);
            when(auth.login(anyString(), anyString())).thenReturn(Map.of("token", "test-token"));
            org.mockito.Mockito.doAnswer(invocation -> {
                java.util.function.Consumer<String> beforePasswordCheck = invocation.getArgument(2);
                beforePasswordCheck.accept(invocation.getArgument(0));
                return auth.login(invocation.getArgument(0), invocation.getArgument(1));
            }).when(auth).login(anyString(), anyString(), org.mockito.ArgumentMatchers.any());
            when(auth.status()).thenReturn(Map.of("initialized", true));
            JwtService jwt = mock(JwtService.class);
            AdminTokenValidator validator = mock(AdminTokenValidator.class);
            when(jwt.validateToken("invalid-token", validator))
                    .thenThrow(new BizException(BizException.UNAUTHORIZED, "invalid"));
            return new AuthController(auth, limiter, resolver, jwt,
                    validator, "unit-test-bootstrap-token-at-least-32-bytes", false, 3_600_000L);
        }
    }
}
