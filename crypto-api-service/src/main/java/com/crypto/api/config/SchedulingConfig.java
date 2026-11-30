package com.crypto.api.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务专用调度器。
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
    public ThreadPoolTaskScheduler taskScheduler(MeterRegistry meterRegistry) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(POOL_SIZE);
        scheduler.setThreadNamePrefix("scheduled-");
        Counter failures = meterRegistry.counter("crypto.scheduled.failures", "executor", "default");
        scheduler.setErrorHandler(error -> {
            failures.increment();
            log.error("Scheduled task failed: errorType={} source={}", error.getClass().getSimpleName(), failureSource(error));
        });
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }

    @Bean(name = "notificationScheduler")
    public ThreadPoolTaskScheduler notificationScheduler(MeterRegistry meterRegistry) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("notification-dispatch-");
        Counter failures = meterRegistry.counter("crypto.scheduled.failures", "executor", "notification");
        scheduler.setErrorHandler(error -> {
            failures.increment();
            log.error("Notification dispatch task failed: errorType={} source={}", error.getClass().getSimpleName(), failureSource(error));
        });
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }

    private static String failureSource(Throwable error) {
        // 保留调用位置用于定位未经过协调器的任务，不记录异常消息、参数或异常代理。
        return java.util.Arrays.stream(error.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("com.crypto."))
                .findFirst().map(StackTraceElement::toString).orElse("unavailable");
    }
}
