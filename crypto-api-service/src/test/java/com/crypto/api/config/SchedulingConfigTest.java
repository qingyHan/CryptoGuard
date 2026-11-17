package com.crypto.api.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * C-05：@Scheduled 任务此前没有专用调度器——上下文里唯一的 TaskScheduler 是 WebSocket 代理的心跳调度器，
 * 定时任务跑在 MessageBroker-* 线程上，慢任务会拖住 STOMP 心跳。
 */
@DisplayName("定时任务调度器（C-05）")
class SchedulingConfigTest {

    static final Set<String> THREADS = ConcurrentHashMap.newKeySet();
    static final Set<String> NOTIFICATION_THREADS = ConcurrentHashMap.newKeySet();
    static CountDownLatch ran;
    static CountDownLatch notificationRan;

    @Configuration
    @EnableScheduling
    static class BrokerLikeContext {
        /** 模拟 WebSocket 代理注册的心跳调度器。 */
        @Bean
        ThreadPoolTaskScheduler messageBrokerTaskScheduler() {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("MessageBroker-");
            return scheduler;
        }

        @Bean
        Job job() {
            return new Job();
        }
    }

    static class Job {
        @Scheduled(fixedDelay = 50)
        void tick() {
            THREADS.add(Thread.currentThread().getName());
            ran.countDown();
        }

        @Scheduled(fixedDelay = 50, scheduler = "notificationScheduler")
        void dispatchNotification() {
            NOTIFICATION_THREADS.add(Thread.currentThread().getName());
            notificationRan.countDown();
        }
    }

    @Test
    @DisplayName("定时任务跑在专用的有界调度器上，通知分发拥有独立调度线程且不占用 WebSocket 代理线程")
    void scheduledJobsRunOnTheirOwnScheduler() {
        THREADS.clear();
        NOTIFICATION_THREADS.clear();
        ran = new CountDownLatch(3);
        notificationRan = new CountDownLatch(2);
        new ApplicationContextRunner()
                .withUserConfiguration(BrokerLikeContext.class, SchedulingConfig.class)
                .run(context -> {
                    assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(notificationRan.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(THREADS).allMatch(name -> name.startsWith("scheduled-"));
                    assertThat(NOTIFICATION_THREADS).allMatch(name -> name.startsWith("notification-dispatch-"));
                    ThreadPoolTaskScheduler scheduler = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                    assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(4);
                    ThreadPoolTaskScheduler notificationScheduler = context.getBean("notificationScheduler",
                            ThreadPoolTaskScheduler.class);
                    assertThat(notificationScheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(1);
                });
    }
}
