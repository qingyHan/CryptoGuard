package com.crypto.collector.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DepthEventProcessorTest {

    @Mock StringRedisTemplate stringRedisTemplate;
    @Mock ValueOperations<String, String> valueOps;
    @Mock KafkaTemplate<String, String> kafkaTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DepthEventProcessor processor;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOps);
        lenient().when(kafkaTemplate.send(any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));
        processor = new DepthEventProcessor(stringRedisTemplate, kafkaTemplate, objectMapper, true, 30);
    }

    private DepthEvent sample() {
        return DepthEvent.builder()
                .symbol("BTC-USDT").sourceSymbol("BTCUSDT").exchange("binance")
                .eventTime(1000L).ingestTime(1050L).lastUpdateId(7L)
                .bids(List.of(new OrderBookLevel(new BigDecimal("60000"), new BigDecimal("1"))))
                .asks(List.of(new OrderBookLevel(new BigDecimal("60001"), new BigDecimal("2"))))
                .build();
    }

    @Test
    void writesRedisSnapshotAndPublishesKafka_whenLeader() {
        processor.setLeadershipGate(() -> Boolean.TRUE);

        processor.process(sample());

        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> valCap = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(keyCap.capture(), valCap.capture(), eq(30L), eq(TimeUnit.SECONDS));
        assertThat(keyCap.getValue()).isEqualTo("market:depth:binance:BTC-USDT");
        assertThat(valCap.getValue()).contains("\"symbol\":\"BTC-USDT\"").contains("60000");

        verify(kafkaTemplate).send(eq(KafkaTopics.CRYPTO_DEPTH), eq("BTC-USDT"), any(String.class));
        assertThat(processor.getProcessedCount()).isEqualTo(1);
    }

    @Test
    void skipsAllWrites_whenNotLeader() {
        processor.setLeadershipGate(() -> Boolean.FALSE);

        processor.process(sample());

        verify(valueOps, never()).set(any(), any(), anyLong(), any());
        verify(kafkaTemplate, never()).send(any(), any(), any());
        assertThat(processor.getProcessedCount()).isZero();
    }

    @Test
    void invalidEventIgnored() {
        processor.setLeadershipGate(() -> Boolean.TRUE);
        DepthEvent invalid = DepthEvent.builder().symbol("BTC-USDT").exchange("binance").build(); // 无档位
        processor.process(invalid);
        verify(valueOps, never()).set(any(), any(), anyLong(), any());
    }

    @Test
    void kafkaDisabled_onlyWritesRedis() {
        DepthEventProcessor noKafka = new DepthEventProcessor(
                stringRedisTemplate, kafkaTemplate, objectMapper, false, 30);
        noKafka.setLeadershipGate(() -> Boolean.TRUE);

        noKafka.process(sample());

        verify(valueOps).set(any(), any(), anyLong(), any());
        verify(kafkaTemplate, never()).send(any(), any(), any());
    }

    @Test
    void exchangeLagDoesNotRecordReceivedOrUnknownClockAsZero() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try {
            processor.setMeterRegistry(registry);
            DepthEvent event = sample();
            processor.process(event);
            event.setEventTimeSource("RECEIVED");
            event.setEventTime(event.getIngestTime());
            processor.process(event);
            assertThat(registry.get("collector.depth.event.time.lag.ms").summary().count()).isZero();
            event.setEventTimeSource("EXCHANGE");
            event.setEventTime(event.getIngestTime() - 50);
            processor.process(event);
            assertThat(registry.get("collector.depth.event.time.lag.ms").summary().count()).isEqualTo(1);
            assertThat(registry.get("collector.depth.event.time.lag.ms").summary().max()).isEqualTo(50);
        } finally {
            registry.close();
        }
    }
}
