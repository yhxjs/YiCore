/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.gateway;

import com.yicore.engine.interaction.crypto.InteractionMasterKeyCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** 为独立短信 demo 初始化接入凭证；动作和实例由业务应用自行注册。 */
@Component
@ConditionalOnProperty(prefix = "yicore.demo.sms", name = "enabled", havingValue = "true")
public class DemoSmsGatewayInitializer implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final InteractionMasterKeyCipher cipher;
    private final String key;
    private final String secret;

    public DemoSmsGatewayInitializer(JdbcTemplate jdbc, InteractionMasterKeyCipher cipher,
                                    @Value("${yicore.demo.sms.key:}") String key,
                                    @Value("${yicore.demo.sms.secret:}") String secret) {
        this.jdbc = jdbc; this.cipher = cipher; this.key = key; this.secret = secret;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (exists()) return;
        try {
            if (!key.matches("[A-Za-z0-9_-]{1,64}") || Base64.getUrlDecoder().decode(secret).length != 32) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("短信 demo 需配置 YICORE_DEMO_SMS_KEY 和 Base64URL 编码的 32 字节 YICORE_DEMO_SMS_SECRET");
        }
        try {
            jdbc.update("""
                    INSERT INTO yc_gateway_provider(tenant_id, gateway_code, gateway_name, description, access_key, secret_ciphertext, enabled)
                    VALUES (1, 'demo_sms', '演示短信网关', '独立短信 demo，提供模拟发送与状态查询', ?, ?, 1)
                    """, key, cipher.encrypt(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (DuplicateKeyException e) {
            if (!exists()) throw new IllegalStateException("短信 demo 的 Access Key 已被其他注册方使用");
        }
    }

    private boolean exists() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM yc_gateway_provider WHERE gateway_code = 'demo_sms'", Integer.class) > 0;
    }
}
