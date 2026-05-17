package com.crypto.collector.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TradeEventProcessorTest {

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;
    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private SymbolMappingClient symbolMappingClient;
    @Mock
    private LakehouseArchiveService lakehouseArchiveService;
    @Mock
    private LakehouseParquetArchiveService lakehouseParquetArchiveService;
    // [H-C4] 新增的依赖；测试用真实实例以保留 normalizeSource / DQ 行为
    private final TradeEventEnricher tradeEventEnricher = new TradeEventEnricher(null) {
        @Override
        public boolean enrich(TradeEvent event) {
            if (event.getSourceExchange() != null) {
                event.setSourceExchange(normalizeSource(event.getSourceExchange()));
            }
            if (event.getDqScore() == null) {
                event.setDqScore(computeDqScore(event));
            }
            return event.getSymbol() != null && !event.getSymbol().isEmpty();
        }
    };

    private TradeEventProcessor processor;

    @AfterEach
    void tearDown() {
        if (processor != null) {
            processor.shutdown();
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void processShouldDropOldestQueuedEventWhenIngressQueueIsFull() throws Exception {
        processor = newProcessor();
        when(symbolMappingClient.mapStdSymbol(anyString(), anyString())).thenReturn("BTC-USDT");
        when(kafkaTemplate.send(eq(KafkaTopics.CRYPTO_TRADES), eq("BTC-USDT"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 1);
        ReflectionTestUtils.setField(processor, "ingressPressureThresholdRatio", 1.1d);

        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger archiveCalls = new AtomicInteger();
        doAnswer(invocation -> {
            int call = archiveCalls.incrementAndGet();
            if (call == 1) {
                firstStarted.countDown();
                assertTrue(releaseFirst.await(1, TimeUnit.SECONDS));
            }
            return null;
        }).when(lakehouseArchiveService).append(any(TradeEvent.class), anyString());

        processor.init();
        processor.process(event(1L));
        assertTrue(firstStarted.await(1, TimeUnit.SECONDS));

        processor.process(event(2L));
        processor.process(event(3L));

        assertEquals(1L, processor.getDroppedEventCount());

        releaseFirst.countDown();
        verify(kafkaTemplate, timeout(1000).times(2))
                .send(eq(KafkaTopics.CRYPTO_TRADES), eq("BTC-USDT"), anyString());
    }

    @Test
    void processShouldCoalesceQueuedHotKeyEventsWhenPressureModeActive() throws Exception {
        processor = newProcessor();
        when(symbolMappingClient.mapStdSymbol(anyString(), anyString())).thenReturn("BTC-USDT");
        when(kafkaTemplate.send(eq(KafkaTopics.CRYPTO_TRADES), eq("BTC-USDT"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 1);
        ReflectionTestUtils.setField(processor, "ingressPressureThresholdRatio", 0.0d);
        ReflectionTestUtils.setField(processor, "ingressHotKeyMinSpacingMsUnderPressure", 0L);

        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch archivedTwoEvents = new CountDownLatch(2);
        List<Long> archivedTradeIds = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger archiveCalls = new AtomicInteger();
        doAnswer(invocation -> {
            TradeEvent tradeEvent = invocation.getArgument(0);
            int call = archiveCalls.incrementAndGet();
            if (call == 1) {
                firstStarted.countDown();
                assertTrue(releaseFirst.await(1, TimeUnit.SECONDS));
            }
            archivedTradeIds.add(tradeEvent.getTradeId());
            archivedTwoEvents.countDown();
            return null;
        }).when(lakehouseArchiveService).append(any(TradeEvent.class), anyString());

        processor.init();
        processor.process(event(1L));
        assertTrue(firstStarted.await(1, TimeUnit.SECONDS));

        processor.process(event(2L));
        processor.process(event(3L));

        assertEquals(1L, processor.getCoalescedEventCount());
        assertEquals(0L, processor.getDroppedEventCount());

        releaseFirst.countDown();
        assertTrue(archivedTwoEvents.await(1, TimeUnit.SECONDS));
        verify(kafkaTemplate, timeout(1000).times(2))
                .send(eq(KafkaTopics.CRYPTO_TRADES), eq("BTC-USDT"), anyString());
        assertEquals(List.of(1L, 3L), archivedTradeIds);
    }

    @Test
    void processShouldThrottleHotKeyWhenPressureSpacingIsViolated() {
        processor = newProcessor();
        when(symbolMappingClient.mapStdSymbol(anyString(), anyString())).thenReturn("BTC-USDT");
        when(kafkaTemplate.send(eq(KafkaTopics.CRYPTO_TRADES), eq("BTC-USDT"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 4);
        ReflectionTestUtils.setField(processor, "ingressPressureThresholdRatio", 0.0d);
        ReflectionTestUtils.setField(processor, "ingressHotKeyMinSpacingMsUnderPressure", 60_000L);

        processor.init();
        processor.process(event(1L));
        processor.process(event(2L));

        assertEquals(1L, processor.getThrottledEventCount());
        verify(kafkaTemplate, timeout(1000).times(1))
                .send(eq(KafkaTopics.CRYPTO_TRADES), eq("BTC-USDT"), anyString());

        List<Map<String, Object>> hotKeys = processor.getIngressHotKeySnapshot(1);
        assertEquals(1, hotKeys.size());
        assertEquals("okx|BTC-USDT", hotKeys.get(0).get("key"));
        assertEquals(1L, ((Number) hotKeys.get(0).get("throttled")).longValue());
    }

    @SuppressWarnings("unchecked")
    private TradeEventProcessor newProcessor() {
        TradeEventProcessor tradeEventProcessor = new TradeEventProcessor(
                kafkaTemplate,
                redisTemplate,
                symbolMappingClient,
                lakehouseArchiveService,
                lakehouseParquetArchiveService,
                tradeEventEnricher);

        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        ReflectionTestUtils.setField(tradeEventProcessor, "ingressDropLogIntervalMs", 1L);
        ReflectionTestUtils.setField(tradeEventProcessor, "redisErrorLogIntervalMs", 30_000L);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressPressureThresholdRatio", 0.95d);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyWindowMs", 60_000L);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyMaxEventsPerWindow", 10_000);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyMinSpacingMsUnderPressure", 0L);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyStateTtlMs", 60_000L);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyLogIntervalMs", 1L);
        return tradeEventProcessor;
    }

    private TradeEvent event(long tradeId) {
        TradeEvent event = new TradeEvent();
        event.setTradeId(tradeId);
        event.setEventType("trade");
        event.setSymbol("BTC-USDT");
        event.setSourceExchange("okx");
        event.setSourceSymbol("BTC-USDT");
        event.setPrice(new BigDecimal("100"));
        event.setQuantity(new BigDecimal("1"));
        event.setTradeTime(System.currentTimeMillis());
        event.setEventTime(System.currentTimeMillis());
        return event;
    }
}
