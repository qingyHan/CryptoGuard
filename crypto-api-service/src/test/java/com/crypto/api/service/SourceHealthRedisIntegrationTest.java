package com.crypto.api.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.crypto.api.config.SourceHealthProperties;
import com.crypto.common.constants.RedisKeys;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;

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
                .withExposedPorts(6379).withLabel("cryptoguard.purpose", "disposable-source-health-verification")
                .withCreateContainerCmdModifier(command -> command.getHostConfig()
                        .withMemory(128L * 1024 * 1024).withNanoCPUs(500_000_000L)
                        .withPortBindings(new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(6379))))) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                SourceHealthEvidenceService service = new SourceHealthEvidenceService(redis, new SourceHealthProperties(), new SimpleMeterRegistry());
                ObjectMapper json = new ObjectMapper();
                assertThat(service.getSourceHealth("okx")).containsEntry("available", false)
                        .containsEntry("updatedAt", null).containsEntry("status", "UNKNOWN");

                Map<String, Object> snapshot = new LinkedHashMap<>(Map.of(
                        "activeSymbols", 1, "healthySymbols", 1, "degradedSymbols", 0, "trackedSymbols", 1,
                        "globalCoverage", 1.0, "minHealthyCoverage", 0.666, "expectedSourceList", List.of("okx"),
                        "sourceActiveSymbols", Map.of("okx", 1, "binance", 0, "bybit", 0)));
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
                assertThat(service.getSourceHealth("okx")).containsEntry("available", true)
                        .containsEntry("connectivityAvailable", false).containsEntry("connectedSourceCount", null)
                        .containsEntry("selectedSourceCoverage", null);
                for (long offset : List.of(-240000L, 60000L)) {
                    redis.opsForValue().set(heartbeatKey, String.valueOf(System.currentTimeMillis() + offset));
                    assertThat(service.getSourceHealth("okx")).containsEntry("available", true)
                            .containsEntry("connectedSources", List.of())
                            .containsEntry("connectivityAvailable", offset < 0)
                            .containsEntry("selectedSourceCoverage", offset < 0 ? 0.0d : null);
                }
                redis.opsForValue().set(heartbeatKey, String.valueOf(System.currentTimeMillis()));
                assertThat(service.getSourceHealth("okx")).containsEntry("available", true)
                        .containsEntry("status", "HEALTHY").containsEntry("qualityStatus", "CURRENT")
                        .containsEntry("connectedSources", List.of("okx"))
                        .containsEntry("selectedSourceCoverage", 1.0d);
                assertThat(service.getSourceHealth(null)).containsEntry("selectedSources", List.of("okx"))
                        .containsEntry("sourceConfigurationAvailable", true).containsEntry("connectedSourceCount", 1);
                assertThat(service.currentMissingRate()).isEqualTo(0.0d);
                snapshot.put("activeSymbols", 0);
                snapshot.put("healthySymbols", 0);
                snapshot.put("globalCoverage", null);
                snapshot.put("sourceActiveSymbols", Map.of("okx", 0, "binance", 0, "bybit", 0));
                redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, json.writeValueAsString(snapshot));
                assertThat(service.getSourceHealth(null)).containsEntry("status", "STARTING")
                        .containsEntry("globalCoverage", null).containsEntry("connectedSourceCount", null);
                assertThat(service.currentMissingRate()).isNull();
                snapshot.put("activeSymbols", 1);
                snapshot.put("degradedSymbols", 1);
                snapshot.put("globalCoverage", 0.0d);
                redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, json.writeValueAsString(snapshot));
                assertThat(service.getSourceHealth(null)).containsEntry("status", "DEGRADED")
                        .containsEntry("globalCoverage", 0.0d).containsEntry("connectedSourceCount", 0);
                assertThat(service.currentMissingRate()).isEqualTo(1.0d);
                redis.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, "{broken");
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getSourceHealth("okx"))
                        .isInstanceOf(org.springframework.dao.DataRetrievalFailureException.class);
            } finally {
                factory.destroy();
            }
        }
    }
}
