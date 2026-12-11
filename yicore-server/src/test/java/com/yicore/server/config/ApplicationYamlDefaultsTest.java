/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

class ApplicationYamlDefaultsTest {

    @Test
    void adminResetIsDisabledByDefault() throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(
                "application-defaults", new ClassPathResource("application.yml"));

        Object value = sources.stream()
                .map(source -> source.getProperty("yicore.security.allow-reset-admin"))
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow();

        assertThat(value).isEqualTo(false);
    }
}
