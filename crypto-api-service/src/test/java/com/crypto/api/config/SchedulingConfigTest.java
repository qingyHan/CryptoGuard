package com.crypto.api.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Instant;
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

    @ParameterizedTest
    @ValueSource(strings = {"taskScheduler", "notificationScheduler"})
    void failedExecutionIsCountedWithoutLoggingItsPayload(String beanName) {
        Logger logger = (Logger) LoggerFactory.getLogger(SchedulingConfig.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new ApplicationContextRunner()
                    .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                    .withUserConfiguration(SchedulingConfig.class)
                    .run(context -> {
                        ThreadPoolTaskScheduler scheduler = context.getBean(beanName, ThreadPoolTaskScheduler.class);
                        scheduler.schedule(() -> {
                            throw new IllegalStateException("SELECT private token=must-not-log");
                        }, Instant.now()).get(5, TimeUnit.SECONDS);
                        String executor = beanName.equals("taskScheduler") ? "default" : "notification";
                        assertThat(context.getBean(MeterRegistry.class).get("crypto.scheduled.failures")
                                .tag("executor", executor).counter().count()).isEqualTo(1);
                    });
            assertThat(appender.list).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).contains("IllegalStateException", "source=com.crypto.")
                        .doesNotContain("must-not-log", "SELECT");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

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
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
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
