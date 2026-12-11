/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import com.yicore.common.security.LoginUser;
import com.yicore.common.security.SecurityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoginProtectionAdminControllerTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContext.clear();
    }

    @Test
    void unlockUsesAuthenticatedAdministratorAndTrustedClientAddress() throws Exception {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new LoginProtectionAdminController(
                        service,
                        new TrustedProxyClientAddressResolver("10.0.0.0/8")))
                .build();
        LoginUser user = new LoginUser(); user.setTenantId(1L); user.setSuperAdmin(true);
        user.setUserId(7L);
        user.setUserName("admin");
        user.setTokenVersion(1L);
        SecurityContext.set(user);

        mvc.perform(post("/api/auth/login-protection/unlock")
                        .with(request -> {
                            request.setRemoteAddr("10.0.0.5");
                            return request;
                        })
                        .header("X-Forwarded-For", "203.0.113.10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"INC-17\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").doesNotExist());

        verify(service).unlockApi("admin", "203.0.113.10", "INC-17");
    }
}
