package com.crypto.collector.config;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.resource.Delay;
import org.springframework.boot.autoconfigure.data.redis.ClientResourcesBuilderCustomizer;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 采集端 Redis 客户端的断线行为（N-03）。
 *
 * <p>Lettuce 默认在断线期间把命令排队，直到命令超时（3 秒）才失败，重连退避最长 30 秒。
 * 选主续约与行情写入因此在 Redis 恢复后仍持续超时约 50 秒。这里改为断线时立即拒绝命令、
 * 重连退避上限 2 秒，让续约失败尽快被识别、Redis 恢复后尽快重新抢到锁。</p>
 */
@Configuration
public class CollectorRedisClientConfig {

    static final Duration RECONNECT_DELAY_MIN = Duration.ofMillis(100);
    static final Duration RECONNECT_DELAY_MAX = Duration.ofSeconds(2);

    @Bean
    LettuceClientConfigurationBuilderCustomizer collectorRedisFailFast() {
        return builder -> builder.clientOptions(ClientOptions.builder()
                .autoReconnect(true)
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .build());
    }

    @Bean
    ClientResourcesBuilderCustomizer collectorRedisReconnectDelay() {
        return builder -> builder.reconnectDelay(
                Delay.exponential(RECONNECT_DELAY_MIN, RECONNECT_DELAY_MAX, 2, TimeUnit.MILLISECONDS));
    }
}
