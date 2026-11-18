package com.crypto.api.security;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/** 审查 R-03：失败计数与窗口过期必须在真实 Redis 上一起写入，窗口不随后续失败延长。 */
@Tag("integration")
@SuppressWarnings("resource")
class LoginAttemptLimiterRedisIntegrationTest {

    @Test
    void theFirstFailureOpensTheWindowAndLaterFailuresDoNotExtendIt() {
        try (GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withExposedPorts(6379)) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(
                    new RedisStandaloneConfiguration(container.getHost(), container.getMappedPort(6379)));
            factory.afterPropertiesSet();
            try {
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                LoginAttemptLimiter limiter = new LoginAttemptLimiter(redis, new RevocationStoreBackoff(),
                        new io.micrometer.core.instrument.simple.SimpleMeterRegistry());

                limiter.recordFailure("alice", "198.51.100.1");
                String key = redis.keys("auth:login:fail:*").iterator().next();
                String account = redis.keys("auth:login:account:*").iterator().next();
                assertThat(redis.opsForValue().get(account)).isEqualTo("1");
                assertThat(redis.getExpire(account)).isPositive();
                Long firstTtl = redis.getExpire(key);
                assertThat(redis.opsForValue().get(key)).isEqualTo("1");
                assertThat(firstTtl).isBetween(LoginAttemptLimiter.WINDOW.toSeconds() - 5, LoginAttemptLimiter.WINDOW.toSeconds());

                redis.expire(key, java.time.Duration.ofSeconds(100));
                limiter.recordFailure("ALICE", "198.51.100.1");
                assertThat(redis.opsForValue().get(key)).isEqualTo("2");
                limiter.recordFailure("alice", "203.0.113.7");
                assertThat(redis.keys("auth:login:fail:*")).hasSize(2);
                assertThat(redis.opsForValue().get(account)).isEqualTo("3");
                assertThat(redis.getExpire(key)).isLessThanOrEqualTo(100L).isPositive();
            } finally {
                factory.destroy();
            }
        }
    }
}
