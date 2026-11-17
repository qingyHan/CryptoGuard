package com.crypto.api.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务专用调度器（C-05 / R-07）。
 *
 * <p>默认 {@code taskScheduler}（4 线程）承载分钟级／小时级后台任务，避免占用 WebSocket
 * {@code MessageBroker-*} 心跳线程；秒级高频告警通知分发使用独立的 {@code notificationScheduler}，
 * 防止慢任务占满默认调度池时拖延告警通知投递。</p>
 */
@Slf4j
@Configuration
public class SchedulingConfig {

    static final int POOL_SIZE = 4;

    @Primary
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

    @Bean(name = "notificationScheduler")
    public ThreadPoolTaskScheduler notificationScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("notification-dispatch-");
        scheduler.setErrorHandler(error -> log.error("Notification dispatch task failed: errorType={}",
                error.getClass().getSimpleName(), error));
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }
}
