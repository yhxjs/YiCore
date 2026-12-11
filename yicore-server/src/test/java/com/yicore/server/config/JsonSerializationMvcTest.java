/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.yicore.engine.flow.FlowDocument;
import com.yicore.engine.web.JsonLongId;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class JsonSerializationMvcTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    WebMvcAutoConfiguration.class))
            .withUserConfiguration(JsonConfiguration.class);

    @Test
    void applicationJsonSerializesIdentifiersAsStringsAndHidesSecrets() throws Exception {
        var sources = new YamlPropertySourceLoader().load(
                "application-defaults", new ClassPathResource("application.yml"));
        runner.withInitializer(context -> sources.forEach(
                source -> context.getEnvironment().getPropertySources().addLast(source)))
                .run(context -> {
                    assertThat(context).hasSingleBean(tools.jackson.databind.json.JsonMapper.class);
                    var converter = context.getBean(RequestMappingHandlerAdapter.class).getMessageConverters()
                            .stream().filter(candidate -> candidate.canWrite(JsonResponse.class, MediaType.APPLICATION_JSON))
                            .findFirst().orElseThrow();
                    assertThat(converter).isInstanceOf(JacksonJsonHttpMessageConverter.class);
                    MockMvcBuilders.webAppContextSetup(context).build().perform(get("/json-contract"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.id").isString())
                            .andExpect(jsonPath("$.id").value("9007199254740993"))
                            .andExpect(jsonPath("$.secret").doesNotExist());
                });
    }

    @Test
    void authoringJsonAcceptsOmittedOptionalPrimitiveFields() {
        runner.run(context -> {
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            mvc.perform(post("/flow-document").contentType(MediaType.APPLICATION_JSON).content("""
                    {"documentVersion":"2.0","nodes":[{"id":"end","kind":"END",
                      "inputs":{"value":{"kind":"CONSTANT","value":"ok"}}}],"edges":[]}
                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[0].inputs.value.value").value("ok"))
                    .andExpect(jsonPath("$.nodes[0].inputs.value.hasDefault").value(false))
                    .andExpect(jsonPath("$.nodes[0].x").value(0.0));
            mvc.perform(post("/flow-document").contentType(MediaType.APPLICATION_JSON).content("""
                    {"documentVersion":"2.0","nodes":[{"id":"end","kind":"END",
                      "inputs":{"value":{"kind":"CONSTANT","value":"ok","unsupported":true}}}],"edges":[]}
                    """))
                    .andExpect(status().isBadRequest());
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class JsonConfiguration {
        @Bean
        JsonController jsonController() {
            return new JsonController();
        }
    }

    @RestController
    static class JsonController {
        @PostMapping("/flow-document")
        FlowDocument document(@RequestBody FlowDocument document) { return document; }

        @GetMapping("/json-contract")
        JsonResponse response() {
            return new JsonResponse(9_007_199_254_740_993L, "server-only");
        }
    }

    public record JsonResponse(@JsonLongId Long id,
                               @JsonIgnore String secret) {
    }
}
