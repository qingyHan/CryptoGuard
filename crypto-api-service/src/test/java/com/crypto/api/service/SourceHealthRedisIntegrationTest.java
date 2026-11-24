package com.crypto.api.service;

import com.crypto.common.constants.RedisKeys;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 仅使用一次性 Redis 容器，验证生产读取服务，不覆盖正在运行的采集键。 */
@Tag("integration")
@SuppressWarnings("resource")
class SourceHealthRedisIntegrationTest {
    @Test
    void rejectsInvalidTimesAndRecoversUsingActualRedis() throws Exception {
        try (GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withExposedPorts(6379).withLabel("cryptoguard.purpose", "disposable-source-health-verification")) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                SourceHealthEvidenceService service = new SourceHealthEvidenceService(redis);
                ObjectMapper json = new ObjectMapper();
                assertThat(service.getSourceHealth("okx")).containsEntry("available", false)
                        .containsEntry("updatedAt", null).containsEntry("status", "UNKNOWN");

                Map<String, Object> snapshot = new LinkedHashMap<>(Map.of(
                        "activeSymbols", 1, "healthySymbols", 1, "degradedSymbols", 0,
                        "globalCoverage", 1.0, "minHealthyCoverage", 0.666,
                        "sourceActiveSymbols", Map.of("okx", 1)));
                redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, json.writeValueAsString(snapshot));
                assertThat(service.getSourceHealth("okx")).containsEntry("available", false)
                        .containsEntry("qualityStatus", "MISSING_TIMESTAMP");
                for (long offset : List.of(-240000L, 60000L)) {
                    long timestamp = System.currentTimeMillis() + offset;
                    snapshot.put("updatedAt", timestamp);
                    redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, json.writeValueAsString(snapshot));
                    assertThat(service.getSourceHealth("okx")).containsEntry("updatedAt", timestamp)
                            .containsEntry("available", false).containsEntry("status", "UNKNOWN")
                            .containsEntry("qualityStatus", offset < 0 ? "STALE" : "FUTURE_TIMESTAMP");
                }
                snapshot.put("updatedAt", System.currentTimeMillis());
                redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, json.writeValueAsString(snapshot));
                String heartbeatKey = RedisKeys.buildSourceLastSeenKey("okx");
                for (long offset : List.of(-240000L, 60000L)) {
                    redis.opsForValue().set(heartbeatKey, String.valueOf(System.currentTimeMillis() + offset));
                    assertThat(service.getSourceHealth("okx")).containsEntry("available", true)
                            .containsEntry("connectedSources", List.of());
                }
                redis.opsForValue().set(heartbeatKey, String.valueOf(System.currentTimeMillis()));
                assertThat(service.getSourceHealth("okx")).containsEntry("available", true)
                        .containsEntry("status", "HEALTHY").containsEntry("qualityStatus", "CURRENT")
                        .containsEntry("connectedSources", List.of("okx"))
                        .containsEntry("selectedSourceCoverage", 1.0d);
                redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, "{broken");
                assertThat(service.getSourceHealth("okx")).containsEntry("available", false)
                        .containsEntry("connectedSources", List.of());
            } finally {
                factory.destroy();
            }
        }
    }
}
