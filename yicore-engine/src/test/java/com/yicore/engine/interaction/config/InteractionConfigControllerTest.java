/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.config;

import com.yicore.common.web.PageResult;
import com.yicore.engine.interaction.crypto.InteractionCryptoSuite;
import com.yicore.engine.interaction.demo.InteractionDemoArchiveService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InteractionConfigControllerTest {
    @org.junit.jupiter.api.BeforeEach void tenantIdentity() {
        var actor = new com.yicore.common.security.LoginUser(); actor.setUserId(1L); actor.setTenantId(1L); actor.setSuperAdmin(true);
        com.yicore.common.security.SecurityContext.set(actor);
    }
    @org.junit.jupiter.api.AfterEach void clearTenantIdentity() { com.yicore.common.security.SecurityContext.clear(); }


    private final InteractionConsumerService consumerService =
            mock(InteractionConsumerService.class);
    private final InteractionOwnKeyService keyService =
            mock(InteractionOwnKeyService.class);
    private final InteractionDemoArchiveService demoArchiveService =
            mock(InteractionDemoArchiveService.class);

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var controller = new InteractionConfigController(consumerService, keyService, demoArchiveService);
        controller.setAccess(com.yicore.engine.security.ResourceAccessTestSupport.allowAll());
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .build();
    }

    @Test
    void exposesConsumerCrudAndEnableOperations() throws Exception {
        InteractionConsumerView view = consumerView();
        when(consumerService.list(any())).thenReturn(
                PageResult.of(List.of(view), 1L, 1, 10));
        when(consumerService.get(7L)).thenReturn(view);
        when(consumerService.create(any())).thenReturn(view);
        when(consumerService.update(eq(7L), any())).thenReturn(view);

        mvc.perform(get("/api/engine/interaction-config/consumers")
                        .param("consumerCode", "settlement"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list[0].consumerCode")
                        .value("settlement"));
        mvc.perform(get("/api/engine/interaction-config/consumers/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(7));
        mvc.perform(post("/api/engine/interaction-config/consumers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validConsumerJson()))
                .andExpect(status().isOk());
        mvc.perform(put("/api/engine/interaction-config/consumers/7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validConsumerJson()))
                .andExpect(status().isOk());
        mvc.perform(put("/api/engine/interaction-config/consumers/7/enable")
                        .param("enable", "0").param("revision", "0"))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/engine/interaction-config/consumers/7"))
                .andExpect(status().isOk());

        verify(consumerService).setEnabled(7L, 0, 0);
        verify(consumerService).delete(7L);
    }

    @Test
    void rejectsConsumerWithoutExplicitExecutionScope() throws Exception {
        mvc.perform(post("/api/engine/interaction-config/consumers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validConsumerJson().replace("\"allowedChainCodes\": [],", "")))
                .andExpect(status().isBadRequest());
        verify(consumerService, never()).create(any());
    }

    @Test
    void generatedAndImportedPrivateKeysAreNoStore() throws Exception {
        when(keyService.generate(any())).thenReturn(generatedKey());
        when(keyService.importKey(any())).thenReturn(generatedKey());
        String request = """
                {
                  "scopeType": "GLOBAL",
                  "scopeRef": "GLOBAL",
                  "cryptoSuite": "RSA_AES",
                  "publicKeyPem": "public",
                  "privateKeyPem": "private"
                }
                """;

        for (String operation : List.of("generate", "import")) {
            mvc.perform(post("/api/engine/interaction-config/keys/" + operation)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(request))
                    .andExpect(status().isOk())
                    .andExpect(header().string(
                            "Cache-Control", containsString("no-store")))
                    .andExpect(header().string("Pragma", "no-cache"))
                    .andExpect(jsonPath("$.data.privateKeyPem")
                            .value(containsString("PRIVATE KEY")));
        }
    }

    @Test
    void keyStatusResponsesNeverContainPrivateMaterial() throws Exception {
        InteractionKeyStatusView status = new InteractionKeyStatusView();
        status.setScopeType(InteractionScopeType.GLOBAL);
        status.setScopeRef("GLOBAL");
        status.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        status.setConfigured(true);
        status.setPublicKeyPem("-----BEGIN PUBLIC KEY-----");
        when(keyService.globalStatuses()).thenReturn(List.of(status));
        when(keyService.status(
                InteractionScopeType.GLOBAL,
                "GLOBAL",
                InteractionCryptoSuite.RSA_AES)).thenReturn(status);

        mvc.perform(get("/api/engine/interaction-config/keys/global"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("privateKey"))))
                .andExpect(content().string(not(containsString("privateKeyCiphertext"))));
        mvc.perform(get("/api/engine/interaction-config/keys/status")
                        .param("scopeType", "GLOBAL")
                        .param("scopeRef", "GLOBAL")
                        .param("cryptoSuite", "RSA_AES"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publicKeyPem").isString())
                .andExpect(content().string(not(containsString("privateKey"))));
    }

    @Test
    void deletesOnlyTheExplicitKeyScopeAndSuite() throws Exception {
        mvc.perform(delete("/api/engine/interaction-config/keys")
                        .param("scopeType", "CONSUMER")
                        .param("scopeRef", "settlement")
                        .param("cryptoSuite", "RSA_AES")
                        .param("expectedKeyVersion", "2094135910020898816"))
                .andExpect(status().isOk());

        verify(keyService).delete(
                InteractionScopeType.CONSUMER,
                "settlement",
                InteractionCryptoSuite.RSA_AES,
                "2094135910020898816");
    }

    @Test
    void downloadsConsumerDemoWithSafeZipHeaders() throws Exception {
        InteractionConsumerView consumer = consumerView();
        InteractionKeyStatusView ownKey = new InteractionKeyStatusView();
        ownKey.setConfigured(true);
        ownKey.setPublicKeyPem("public-key");
        when(consumerService.get(7L)).thenReturn(consumer);
        when(keyService.effectiveStatus("settlement", InteractionCryptoSuite.RSA_AES))
                .thenReturn(ownKey);
        when(demoArchiveService.create("python", consumer, "public-key"))
                .thenReturn(new byte[]{1, 2, 3});

        mvc.perform(get("/api/engine/interaction-config/consumers/7/demo/python"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/zip"))
                .andExpect(header().string(
                        "Content-Disposition",
                        "attachment; filename=\"yicore-webhook-settlement-python.zip\""))
                .andExpect(content().bytes(new byte[]{1, 2, 3}));
    }

    private static InteractionConsumerView consumerView() {
        InteractionConsumerView view = new InteractionConsumerView();
        view.setId(7L);
        view.setConsumerCode("settlement");
        view.setConsumerName("结算平台");
        view.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        view.setCallbackOrigin("https://callback.example.com");
        view.setEnable(1);
        return view;
    }

    private static InteractionGeneratedKeyView generatedKey() {
        InteractionGeneratedKeyView view = new InteractionGeneratedKeyView();
        view.setScopeType(InteractionScopeType.GLOBAL);
        view.setScopeRef("GLOBAL");
        view.setCryptoSuite(InteractionCryptoSuite.RSA_AES);
        view.setPublicKeyPem("-----BEGIN PUBLIC KEY-----");
        view.setPrivateKeyPem("-----BEGIN PRIVATE KEY-----");
        view.setKeyFingerprint("fingerprint");
        return view;
    }

    private static String validConsumerJson() {
        return """
                {
                  "consumerCode": "settlement",
                  "consumerName": "结算平台",
                  "cryptoSuite": "RSA_AES",
                  "callbackOrigin": "https://callback.example.com",
                  "consumerPublicKey": "public-key",
                  "allowedChainCodes": [],
                  "enable": 1
                }
                """;
    }
}
