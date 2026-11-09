package com.crypto.api.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务专用调度器（C-05）。
 *
 * <p>此前没有配置 TaskScheduler：上下文里唯一的调度器是 WebSocket 代理的心跳调度器，二十多个 {@code @Scheduled}
 * 任务都跑在 {@code MessageBroker-*} 线程上，慢任务会拖住 STOMP 心跳。名为 {@code taskScheduler} 的 Bean
 * 由 {@code @Scheduled} 优先选用；4 个线程足以让分钟级任务互不阻塞，异常只记日志不终止后续调度。
 * 通知分发、回测任务等有各自的执行器，不在此列。</p>
 */
@Slf4j
@Configuration
public class SchedulingConfig {

    static final int POOL_SIZE = 4;

    @Bean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(POOL_SIZE);
        scheduler.setThreadNamePrefix("scheduled-");
        scheduler.setErrorHandler(error -> log.error("Scheduled task failed: errorType={}",
                error.getClass().getSimpleName(), error));
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }
}
