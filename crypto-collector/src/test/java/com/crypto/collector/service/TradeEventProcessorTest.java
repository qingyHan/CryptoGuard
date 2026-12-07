package com.crypto.collector.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.monitoring.KafkaTopicObservation;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.entity.TradeDlqEnvelope;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TradeEventProcessorTest {

    @Test
    void ingressDeduplicationUsesEventIdentityBeforeArchivingAndPublishing() {
        processor = newProcessor();
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        TradeEvent first = event(101L);
        TradeEvent remappedReplay = event(101L);
        remappedReplay.setSymbol("BTC-USDC");
        TradeEvent otherInstrument = event(101L);
        otherInstrument.setSourceSymbol("BTC-USDT-SWAP");
        TradeEvent bybitFirst = event(102L);
        bybitFirst.setSourceExchange("bybit");
        bybitFirst.setTradeId(null);
        bybitFirst.setSourceTradeId("native-a");
        TradeEvent bybitSecond = JsonUtil.fromJsonOrThrow(JsonUtil.toJson(bybitFirst), TradeEvent.class);
        bybitSecond.setSourceTradeId("native-b");
        TradeEvent bybitReplay = JsonUtil.fromJsonOrThrow(JsonUtil.toJson(bybitFirst), TradeEvent.class);
        TradeEvent firstOrder = event(103L);
        firstOrder.setTradeId(null);
        firstOrder.setBuyerOrderId(1001L);
        TradeEvent otherOrder = JsonUtil.fromJsonOrThrow(JsonUtil.toJson(firstOrder), TradeEvent.class);
        otherOrder.setBuyerOrderId(1002L);
        TradeEvent delayedReplay = JsonUtil.fromJsonOrThrow(JsonUtil.toJson(firstOrder), TradeEvent.class);
        delayedReplay.setEventTime(firstOrder.getEventTime() + 1L);

        List.of(first, remappedReplay, otherInstrument, bybitFirst, bybitSecond,
                bybitReplay, firstOrder, otherOrder, delayedReplay).forEach(processor::process);

        ArgumentCaptor<TradeEvent> archived = ArgumentCaptor.forClass(TradeEvent.class);
        verify(lakehouseArchiveService, org.mockito.Mockito.times(6)).append(archived.capture(), anyString());
        assertEquals(List.of(first.getEventId(), otherInstrument.getEventId(), bybitFirst.getEventId(),
                        bybitSecond.getEventId(), firstOrder.getEventId(), otherOrder.getEventId()),
                archived.getAllValues().stream().map(TradeEvent::getEventId).toList());
        verify(kafkaTemplate, org.mockito.Mockito.times(6)).send(any(org.springframework.messaging.Message.class));
        assertEquals(3, processor.getIngestDedupHits());
    }

    @Test
    void fencedEventMustNotPoisonDedupWhenReplayedAfterRecovery() {
        processor = newProcessor();
        java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean(false);
        processor.setLeadershipGate(active::get, () -> "run");
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        processor.process(event(71L));
        assertEquals(1, processor.getDroppedEventCount());
        active.set(true);
        processor.process(event(71L));
        verify(kafkaTemplate).send(any(org.springframework.messaging.Message.class));
        assertEquals(0, processor.getIngestDedupHits());
    }

    @Test
    void oldConnectionGenerationMustRemainFencedAfterReacquisition() {
        processor = newProcessor();
        processor.setLeadershipGate(() -> true, () -> "run", () -> 2L);
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        processor.process(event(72L), 1L);
        assertEquals(1, processor.getDroppedEventCount());
        org.mockito.Mockito.verifyNoInteractions(lakehouseArchiveService, kafkaTemplate);
        processor.process(event(72L), 2L);
        verify(kafkaTemplate).send(any(org.springframework.messaging.Message.class));
        assertEquals(0, processor.getIngestDedupHits());
    }

    @Test
    void ownershipLostDuringEnrichmentMustNotPoisonDedup() {
        processor = newProcessor();
        AtomicInteger checks = new AtomicInteger();
        processor.setLeadershipGate(() -> checks.getAndIncrement() != 1, () -> "run");
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        processor.process(event(73L));
        assertEquals(1, processor.getDroppedEventCount());
        org.mockito.Mockito.verifyNoInteractions(lakehouseArchiveService, kafkaTemplate);
        processor.process(event(73L));
        verify(kafkaTemplate).send(any(org.springframework.messaging.Message.class));
        assertEquals(0, processor.getIngestDedupHits());
    }

    @Test
    void queuedEventMustKeepItsOriginalGenerationAndAllowRecoveryReplay() throws Exception {
        processor = newProcessor();
        java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong(1);
        processor.setLeadershipGate(() -> true, () -> "run", generation::get);
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            if (((TradeEvent) call.getArgument(0)).getTradeId() == 1L) {
                entered.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
            }
            return null;
        }).when(lakehouseArchiveService).append(any(TradeEvent.class), anyString());
        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 4);
        processor.init();
        try {
            processor.process(event(1L));
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            processor.process(event(2L));
            generation.set(2);
        } finally {
            release.countDown();
        }
        // 停止会排空队列，确保旧代次事件已经出队并被拒绝，再重送同一 tradeId。
        verify(kafkaTemplate, timeout(1000)).send(any(org.springframework.messaging.Message.class));
        processor.shutdown();
        assertEquals(1, processor.getDroppedEventCount());
        processor.process(event(2L));
        verify(kafkaTemplate, org.mockito.Mockito.times(2)).send(any(org.springframework.messaging.Message.class));
        assertEquals(0, processor.getIngestDedupHits());
    }

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private SourceMarketStateWriter sourceMarketStateWriter;
    @Mock
    private LakehouseArchiveService lakehouseArchiveService;
    @Mock
    private LakehouseParquetArchiveService lakehouseParquetArchiveService;
    private final TradeEventEnricher tradeEventEnricher = new TradeEventEnricher(mock(SymbolMappingClient.class));

    private TradeEventProcessor processor;

    @AfterEach
    void tearDown() {
        if (processor != null) {
            processor.shutdown();
        }
    }

    @Test
    void processShouldApplyBackpressureWithoutDroppingQueuedEvents() throws Exception {
        processor = newProcessor();
        when(kafkaTemplate.send(org.mockito.ArgumentMatchers.<org.springframework.messaging.Message<?>>any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 1);
        ReflectionTestUtils.setField(processor, "ingressPressureThresholdRatio", 1.1d);

        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch archivedThreeEvents = new CountDownLatch(3);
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
            archivedThreeEvents.countDown();
            return null;
        }).when(lakehouseArchiveService).append(any(TradeEvent.class), anyString());

        processor.init();
        processor.process(event(1L));
        assertTrue(firstStarted.await(1, TimeUnit.SECONDS));

        processor.process(event(2L));
        CompletableFuture<Void> thirdEnqueue = CompletableFuture.runAsync(() -> processor.process(event(3L)));
        assertThrows(TimeoutException.class, () -> thirdEnqueue.get(100, TimeUnit.MILLISECONDS));
        assertEquals(0L, processor.getDroppedEventCount());

        releaseFirst.countDown();
        thirdEnqueue.get(1, TimeUnit.SECONDS);
        assertTrue(archivedThreeEvents.await(1, TimeUnit.SECONDS));
        verify(kafkaTemplate, timeout(1000).times(3))
                .send(any(org.springframework.messaging.Message.class));
        assertEquals(0L, processor.getCoalescedEventCount());
        assertEquals(List.of(1L, 2L, 3L), archivedTradeIds);
    }

    @Test
    void processShouldNotThrottleHotKeyWhenIngressIsUnderPressure() {
        processor = newProcessor();
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 4);
        ReflectionTestUtils.setField(processor, "ingressPressureThresholdRatio", 0.0d);

        processor.init();
        processor.process(event(1L));
        processor.process(event(2L));

        assertEquals(0L, processor.getThrottledEventCount());
        verify(kafkaTemplate, timeout(1000).times(2))
                .send(org.mockito.ArgumentMatchers.<org.springframework.messaging.Message<?>>any());

        List<Map<String, Object>> hotKeys = processor.getIngressHotKeySnapshot(1);
        assertEquals(1, hotKeys.size());
        assertEquals("okx|BTC-USDT", hotKeys.get(0).get("key"));
        assertEquals(0L, ((Number) hotKeys.get(0).get("throttled")).longValue());
    }

    @Test
    void processShouldAcceptHotKeyWithoutRateLimit() {
        processor = newProcessor();
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.setField(processor, "ingressQueueCapacity", 16);
        ReflectionTestUtils.setField(processor, "ingressPressureThresholdRatio", 1.0d);

        processor.init();
        processor.process(event(1L));
        processor.process(event(2L));

        verify(kafkaTemplate, timeout(1000).times(2))
                .send(org.mockito.ArgumentMatchers.<org.springframework.messaging.Message<?>>any());
        assertEquals(0L, processor.getThrottledEventCount());
        assertEquals(0L, processor.getDroppedEventCount());
    }

    @Test
    void egressLagIsRecordedPerSourceSoOneLaggingExchangeIsVisible() {
        // N-15：此前只有一个不带标签的汇总，Binance 单源积压被其余来源的低延迟平均掉，告警看不到
        processor = newProcessor();
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        processor.setMeterRegistry(registry);
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        TradeEvent okx = event(81L);
        TradeEvent binance = event(82L);
        binance.setSourceExchange("binance");
        binance.setEventTime(System.currentTimeMillis() - 30_000L);

        processor.process(okx);
        processor.process(binance);

        io.micrometer.core.instrument.DistributionSummary okxLag =
                registry.get("collector.event.time.lag.ms").tag("source", "okx").summary();
        io.micrometer.core.instrument.DistributionSummary binanceLag =
                registry.get("collector.event.time.lag.ms").tag("source", "binance").summary();
        assertEquals(1L, okxLag.count());
        assertEquals(1L, binanceLag.count());
        assertTrue(okxLag.max() < 10_000d);
        assertTrue(binanceLag.max() >= 30_000d);
    }

    @Test
    void sourceMarketStateReceivesCanonicalEventWithoutOwningRedisWrites() {
        processor = newProcessor();
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        TradeEvent tradeEvent = event(1L);
        processor.process(tradeEvent);
        verify(sourceMarketStateWriter).write(tradeEvent);
        assertTrue(tradeEvent.getEventId() != null && !tradeEvent.getEventId().isBlank());
        verify(lakehouseArchiveService).append(eq(tradeEvent), anyString());
    }

    @Test
    void publishesOnlyBrokerAcknowledgementsAndKeepsReadinessWithinItsLeadershipGeneration() {
        processor = newProcessor();
        AtomicLong generation = new AtomicLong(1L);
        processor.setLeadershipGate(() -> true, () -> "run-" + generation.get(), generation::get);
        var oldAck = new CompletableFuture<SendResult<String, String>>();
        var currentAck = new CompletableFuture<SendResult<String, String>>();
        var brokerResult = new SendResult<>(new ProducerRecord<>(KafkaTopics.CRYPTO_TRADES, "BTC-USDT", "{}"),
                new RecordMetadata(new TopicPartition(KafkaTopics.CRYPTO_TRADES, 0), 0L, 0, 0L, 8, 2));
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(oldAck).thenReturn(currentAck);
        processor.publishKafkaObservations();
        processor.process(event(91L));
        processor.publishKafkaObservations();
        verifyNoInteractions(redisTemplate);

        generation.incrementAndGet();
        oldAck.complete(brokerResult);
        long oldAckAt = processor.getLastKafkaAckAtMs(1L);
        assertTrue(oldAckAt > 0L);
        assertEquals(0L, processor.getLastKafkaAckAtMs(2L));
        processor.process(event(92L));
        currentAck.complete(brokerResult);
        long currentAckAt = processor.getLastKafkaAckAtMs(2L);
        assertTrue(currentAckAt > 0L);
        assertEquals(2L, processor.getMessageCount().get());
        verifyNoInteractions(redisTemplate);

        processor.publishKafkaObservations();
        processor.publishKafkaObservations();
        verify(redisTemplate).execute(
                org.mockito.ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(KafkaTopicObservation.key(KafkaTopics.CRYPTO_TRADES))),
                eq("2"), eq(Long.toString(Math.max(oldAckAt, currentAckAt))), eq("CollectorService"), anyString());
        verifyNoMoreInteractions(redisTemplate);
    }

    @Test
    void failedSendsAndAmbiguousRedisWritesAreNotCountedInLaterBatches() {
        processor = newProcessor();
        var failedSend = new CompletableFuture<SendResult<String, String>>();
        when(kafkaTemplate.send(any(org.springframework.messaging.Message.class)))
                .thenReturn(failedSend)
                .thenReturn(CompletableFuture.completedFuture(null));
        processor.process(event(93L));
        failedSend.completeExceptionally(new IllegalStateException("broker unavailable"));
        assertEquals(0L, processor.getLastKafkaAckAtMs(0L));
        processor.publishKafkaObservations();
        verifyNoInteractions(redisTemplate);

        var keys = List.of(KafkaTopicObservation.key(KafkaTopics.CRYPTO_TRADES));
        when(redisTemplate.execute(org.mockito.ArgumentMatchers.<RedisScript<Long>>any(),
                eq(keys), eq("1"), anyString(), eq("CollectorService"), anyString()))
                .thenThrow(new IllegalStateException("Redis response unavailable"))
                .thenReturn(1L);
        processor.process(event(94L));
        processor.publishKafkaObservations();
        processor.publishKafkaObservations();
        processor.process(event(95L));
        processor.publishKafkaObservations();
        var series = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate, org.mockito.Mockito.times(2)).execute(
                org.mockito.ArgumentMatchers.<RedisScript<Long>>any(),
                eq(keys), eq("1"), anyString(), eq("CollectorService"), series.capture());
        assertNotEquals(UUID.fromString(series.getAllValues().get(0)), UUID.fromString(series.getAllValues().get(1)));
        verifyNoMoreInteractions(redisTemplate);
    }

    @Test
    void kafkaSendFailureShouldWriteReplayableDlqEnvelope() throws Exception {
        processor = newProcessor();
        ReflectionTestUtils.setField(processor, "kafkaDlqTopic", "crypto-trades-dlq");
        when(kafkaTemplate.send(eq("crypto-trades-dlq"), eq("BTC-USDT"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        TradeEvent event = event(7L);
        event.setEventId("event-7");
        String payload = JsonUtil.toJson(event);

        ReflectionTestUtils.invokeMethod(
                processor,
                "handleKafkaSendFailure",
                event,
                payload,
                new IllegalStateException("broker unavailable"));

        verify(lakehouseArchiveService).persistDurableRecovery(
                eq("kafka_send_failure"), anyLong(), any(TradeDlqEnvelope.class));
        ArgumentCaptor<String> envelopeCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq("crypto-trades-dlq"), eq("BTC-USDT"), envelopeCaptor.capture());
        TradeDlqEnvelope envelope = JsonUtil.fromJsonOrThrow(envelopeCaptor.getValue(), TradeDlqEnvelope.class);
        assertEquals(TradeDlqEnvelope.SCHEMA_ID, envelope.getSchemaVersion());
        assertEquals("crypto-trades", envelope.getOriginalTopic());
        assertEquals("event-7", envelope.getEventId());
        assertEquals(payload, envelope.getPayload());
        assertEquals(0, envelope.getReplayAttempts());
        assertTrue(envelope.isReplayable("crypto-trades"));
    }

    @Test
    void kafkaDlqAttemptContinuesWhenLocalRecoveryFails() throws Exception {
        processor = newProcessor();
        ReflectionTestUtils.setField(processor, "kafkaDlqTopic", "crypto-trades-dlq");
        doThrow(new java.io.IOException("disk unavailable"))
                .when(lakehouseArchiveService)
                .persistDurableRecovery(eq("kafka_send_failure"), anyLong(), any(TradeDlqEnvelope.class));
        when(kafkaTemplate.send(eq("crypto-trades-dlq"), eq("BTC-USDT"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        ReflectionTestUtils.invokeMethod(
                processor,
                "handleKafkaSendFailure",
                event(8L),
                "{\"eventId\":\"event-8\"}",
                new IllegalStateException("broker unavailable"));

        verify(kafkaTemplate).send(eq("crypto-trades-dlq"), eq("BTC-USDT"), anyString());
    }

    private TradeEventProcessor newProcessor() {
        TradeEventProcessor tradeEventProcessor = new TradeEventProcessor(
                kafkaTemplate,
                sourceMarketStateWriter,
                lakehouseArchiveService,
                lakehouseParquetArchiveService,
                tradeEventEnricher,
                new KafkaAckObservationPublisher(redisTemplate));

        ReflectionTestUtils.setField(tradeEventProcessor, "redisErrorLogIntervalMs", 30_000L);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressPressureThresholdRatio", 0.95d);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyWindowMs", 60_000L);
        ReflectionTestUtils.setField(tradeEventProcessor, "ingressHotKeyStateTtlMs", 60_000L);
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
