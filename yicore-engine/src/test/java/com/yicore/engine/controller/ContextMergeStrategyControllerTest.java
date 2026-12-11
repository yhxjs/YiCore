/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.runtime.context.ContextMergeStrategy;
import com.yicore.runtime.context.ContextMergeStrategyRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ContextMergeStrategyControllerTest {

    private static final ContextMergeStrategy FIRST =
            (path, values) -> values.getFirst().value();
    private static final ContextMergeStrategy LAST =
            (path, values) -> values.getLast().value();

    @Test
    void exposesRegisteredStrategyNamesInRegistryOrder() throws Exception {
        ContextMergeStrategyRegistry registry = ContextMergeStrategyRegistry.of(Map.of(
                "priorityMerge", FIRST,
                "orderedJoin", LAST
        ));
        MockMvc mvc = mvc(registry);

        mvc.perform(get("/api/engine/authoring/context-merge-strategies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", contains(
                        "orderedJoin", "priorityMerge")));
    }

    @Test
    void exposesEmptyArrayWhenNoStrategiesAreRegistered() throws Exception {
        MockMvc mvc = mvc(ContextMergeStrategyRegistry.empty());

        mvc.perform(get("/api/engine/authoring/context-merge-strategies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    private static MockMvc mvc(ContextMergeStrategyRegistry registry) {
        return MockMvcBuilders.standaloneSetup(
                        new ContextMergeStrategyController(registry))
                .build();
    }
}
