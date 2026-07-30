package com.crypto.api.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.lang.NonNull;

/**
 * Redis Pub/Sub 消息基础设施配置。
 *
 * <p>业务缓存统一使用 Spring Boot 提供的 StringRedisTemplate；复杂值由生产者显式序列化为
 * 无 Java 类型元数据的 JSON。本类只负责实时消息监听容器，不承担缓存序列化配置。</p>
 */
@Slf4j
@Configuration
public class RedisMessagingConfig {

    @Bean
    @NonNull
    public RedisMessageListenerContainer redisMessageListenerContainer(
            @NonNull RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        log.info("Redis 消息监听容器配置完成");
        return container;
    }
}
