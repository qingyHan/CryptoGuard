package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 独立 Redis 验证共享 DepthEvent JSON 的读取、缺失、拒绝与恢复，不接触项目旧卷。 */
@Tag("integration")
@SuppressWarnings("resource")
class OrderbookSourceRedisIntegrationTest {
    @Test
    void readsActualRedisSnapshotAndRecoversAfterRejectedData() throws Exception {
        try (GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withExposedPorts(6379).withLabel("cryptoguard.purpose", "disposable-verification")) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                ObjectMapper json = new ObjectMapper();
                Instant now = Instant.parse("2026-09-19T00:00:01Z");
                OrderbookSourceImpl source = new OrderbookSourceImpl(redis, json, 15000, Clock.fixed(now, ZoneOffset.UTC));
                MarketEvent trigger = MarketEvent.builder().symbol("BTC-USDT")
                        .triggerTime(LocalDateTime.ofInstant(now, ZoneOffset.UTC)).build();
                String key = "market:depth:binance:BTC-USDT";
                assertThat(source.latestNear(trigger)).containsEntry("missingReason", "no_snapshot");
                DepthEvent event = DepthEvent.builder().symbol("BTC-USDT").exchange("binance")
                        .eventTime(now.toEpochMilli() - 500).ingestTime(now.toEpochMilli() - 500)
                        .eventTimeSource("RECEIVED")
                        .bids(List.of(new OrderBookLevel(new BigDecimal("100"), BigDecimal.ONE)))
                        .asks(List.of(new OrderBookLevel(new BigDecimal("101"), BigDecimal.ONE))).build();
                redis.opsForValue().set(key, json.writeValueAsString(event));
                assertThat(source.latestNear(trigger)).containsEntry("available", true)
                        .containsEntry("observedAt", null).containsEntry("availableAt", null);
                event.setSymbol("ETH-USDT");
                redis.opsForValue().set(key, json.writeValueAsString(event));
                assertThat(source.latestNear(trigger)).containsEntry("missingReason", "scope_mismatch");
                redis.opsForValue().set(key, "{broken");
                assertThat(source.latestNear(trigger)).containsEntry("missingReason", "invalid_snapshot");
                event.setSymbol("BTC-USDT");
                redis.opsForValue().set(key, json.writeValueAsString(event));
                assertThat(source.latestNear(trigger)).containsEntry("qualityStatus", "PASSED");
                redis.expireAt(key, Instant.EPOCH);
                assertThat(source.latestNear(trigger)).containsEntry("missingReason", "no_snapshot");
            } finally {
                factory.destroy();
            }
        }
    }
}
