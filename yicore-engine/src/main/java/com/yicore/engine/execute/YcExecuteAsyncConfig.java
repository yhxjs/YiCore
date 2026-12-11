/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.execute;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/** 持久化异步执行 Worker 的本地有界线程池。 */
@Configuration
public class YcExecuteAsyncConfig {

    @Bean(name = "ycExecuteExecutor")
    public ThreadPoolTaskExecutor ycExecuteExecutor(ExecutionProperties props) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(props.getAsync().getCorePoolSize());
        ex.setMaxPoolSize(props.getAsync().getMaxPoolSize());
        ex.setQueueCapacity(props.getAsync().getQueueCapacity());
        ex.setThreadNamePrefix(props.getAsync().getThreadNamePrefix());
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationMillis(
                Math.max(1L, props.getAsync().getShutdownGraceMs()));
        ex.initialize();
        return ex;
    }

    @Bean(name = "ycCallbackExecutor")
    public ThreadPoolTaskExecutor ycCallbackExecutor(ExecutionProperties props) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        int workerThreads = props.getCallback().getWorkerThreads();
        ex.setCorePoolSize(workerThreads);
        ex.setMaxPoolSize(workerThreads);
        ex.setQueueCapacity(props.getCallback().getMaxInFlight());
        ex.setThreadNamePrefix(props.getCallback().getThreadNamePrefix());
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationMillis(
                Math.max(1L, props.getCallback().getShutdownGraceMs()));
        ex.initialize();
        return ex;
    }
}
