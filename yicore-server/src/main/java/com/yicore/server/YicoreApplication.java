/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.yicore")
@MapperScan({
        "com.yicore.engine.mapper",
        "com.yicore.engine.interaction.mapper"
})
@MapperScan(value = "com.yicore.engine.reference", annotationClass = Mapper.class)
public class YicoreApplication {
    public static void main(String[] args) {
        SpringApplication.run(YicoreApplication.class, args);
    }
}
