package com.crypto.common.constants;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.entity.DqSuspectEvent;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.OrderBookLevel;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class KafkaTopicPayloadContractTest {

    private static final Map<String, Class<?>> CORE_PAYLOAD_CLASSES = new LinkedHashMap<>();

    static {
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_TRADES, TradeEvent.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_TRADES_DWD, TradeEvent.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE, DqRejectedTradeEvent.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_TRADES_SUSPECT, DqSuspectEvent.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_KLINE, KlineData.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_ALERTS, AlertRecord.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_ARBITRAGE, ArbitrageAlertEvent.class);
        CORE_PAYLOAD_CLASSES.put(KafkaTopics.CRYPTO_DEPTH, DepthEvent.class);
    }

    @Test
    void coreTopicsExposeMachineReadablePayloadClasses() {
        CORE_PAYLOAD_CLASSES.forEach((topic, payloadClass) -> {
            KafkaTopics.TopicContract contract = contract(topic);

            assertEquals(payloadClass, contract.payloadClass(), topic);
            assertFalse(contract.payload().isBlank(), topic);
            assertFalse(contract.schemaVersion().isBlank(), topic);
        });
        KafkaTopics.contracts().stream().filter(contract -> contract.payloadClass() == KlineData.class)
                .forEach(contract -> assertEquals(KlineData.SCHEMA_ID, contract.schemaVersion(), contract.topic()));
    }

    @Test
    void coreTopicPayloadsRoundTripThroughJsonUtil() {
        CORE_PAYLOAD_CLASSES.keySet().forEach(topic -> {
            KafkaTopics.TopicContract contract = contract(topic);
            Object original = samplePayload(topic);

            String json = JsonUtil.toJson(original);
            assertNotNull(json, topic);

            Object restored = JsonUtil.fromJsonOrThrow(json, contract.payloadClass());

            assertNotNull(restored, topic);
            assertInstanceOf(contract.payloadClass(), restored, topic);
            assertTopicSpecificFields(topic, restored);
        });
    }

    @Test
    void activeTopicsDeclareBothSidesOfTheirRuntimeFlow() {
        KafkaTopics.contracts().stream()
                .filter(KafkaTopics.TopicContract::requiresRuntimeFlow)
                .forEach(contract -> {
                    assertFalse(contract.producers().isEmpty(), contract.topic() + " must declare a producer");
                    assertFalse(contract.consumers().isEmpty(), contract.topic() + " must declare a consumer");
                });

        KafkaTopics.TopicContract quarantine = contract(KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE);
        assertEquals(List.of("KafkaConsumerService", "DqDiagnosticJob"), quarantine.consumers());
    }

    private static KafkaTopics.TopicContract contract(String topic) {
        return KafkaTopics.contracts().stream()
                .filter(item -> topic.equals(item.topic()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing Kafka topic contract: " + topic));
    }

    private static Object samplePayload(String topic) {
        return switch (topic) {
            case KafkaTopics.CRYPTO_TRADES, KafkaTopics.CRYPTO_TRADES_DWD -> tradeEvent();
            case KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE -> dqRejectedTradeEvent();
            case KafkaTopics.CRYPTO_TRADES_SUSPECT -> dqSuspectEvent();
            case KafkaTopics.CRYPTO_KLINE -> klineData();
            case KafkaTopics.CRYPTO_ALERTS -> alertRecord();
            case KafkaTopics.CRYPTO_ARBITRAGE -> arbitrageAlertEvent();
            case KafkaTopics.CRYPTO_DEPTH -> depthEvent();
            default -> throw new AssertionError("No sample payload for topic: " + topic);
        };
    }

    private static TradeEvent tradeEvent() {
        TradeEvent event = TradeEvent.builder()
                .eventType("trade")
                .eventTime(1_780_000_000_001L)
                .symbol("BTC-USDT")
                .sourceExchange("binance")
                .sourceSymbol("BTCUSDT")
                .tradeId(9081726354L)
                .price(new BigDecimal("92500.50000000"))
                .quantity(new BigDecimal("0.12345678"))
                .buyerOrderId(1001L)
                .sellerOrderId(1002L)
                .tradeTime(1_780_000_000_000L)
                .isBuyerMaker(Boolean.TRUE)
                .latencyMs(1L)
                .clockSkewMs(-2L)
                .dqScore(new BigDecimal("0.9900"))
                .build();
        event.ensureCanonicalMetadata();
        return event;
    }

    private static DqRejectedTradeEvent dqRejectedTradeEvent() {
        return DqRejectedTradeEvent.builder()
                .eventTime(1_780_000_000_001L)
                .quarantinedAt(1_780_000_001_001L)
                .stdSymbol("BTC-USDT")
                .sourceExchange("binance")
                .sourceSymbol("BTCUSDT")
                .tradeId("bad-trade-1")
                .side("SELL")
                .price(new BigDecimal("-1.00"))
                .quantity(new BigDecimal("0.2500"))
                .quoteQty(new BigDecimal("-0.2500"))
                .latencyMs(5L)
                .dqScore(new BigDecimal("0.1000"))
                .reasonCode("NEGATIVE_PRICE")
                .reasonDetail("price must be positive")
                .stage("dwd-cleaning")
                .rawEventJson("{\"fixture\":true}")
                .build();
    }

    private static DqSuspectEvent dqSuspectEvent() {
        return DqSuspectEvent.builder()
                .eventId("suspect-contract-1")
                .timestamp(1_780_000_002_000L)
                .symbol("BTC-USDT")
                .suspectSource("bybit")
                .sourceMedian(90_000.0)
                .consensusMedian(92_500.0)
                .deviation(2_500.0)
                .stddev(700.0)
                .deviationSigma(3.5714)
                .build();
    }

    private static KlineData klineData() {
        return KlineData.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .openTime(LocalDateTime.of(2026, 6, 18, 1, 0))
                .closeTime(LocalDateTime.of(2026, 6, 18, 1, 0, 59))
                .open(new BigDecimal("92500.00"))
                .high(new BigDecimal("92610.00"))
                .low(new BigDecimal("92480.00"))
                .close(new BigDecimal("92590.00"))
                .volume(new BigDecimal("18.2500"))
                .quoteVolume(new BigDecimal("1689700.5000"))
                .trades(2048)
                .insertTime(LocalDateTime.of(2026, 6, 18, 1, 1))
                .build();
    }

    private static AlertRecord alertRecord() {
        return AlertRecord.builder()
                .id(101L)
                .alertId("alert-1780000000000-contract")
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .symbol("BTC-USDT")
                .severity(AlertSeverity.HIGH)
                .triggerTime(LocalDateTime.of(2026, 6, 18, 1, 2, 3))
                .currentPrice(new BigDecimal("92590.00"))
                .changePercent(new BigDecimal("0.1400"))
                .message("套利机会超过阈值")
                .metadata(Map.of(
                        "minExchange", "okx",
                        "maxExchange", "binance",
                        "spreadPct", "0.14"))
                .strategyId(7L)
                .tenantId(1L)
                .userId(2L)
                .sourceExchange("binance")
                .dqScore(new BigDecimal("0.9800"))
                .lifecycleStatus(AlertLifecycleStatus.OPEN)
                .fingerprint("BTC-USDT:ARBITRAGE")
                .dedupCount(1)
                .firstSeenAt(LocalDateTime.of(2026, 6, 18, 1, 2))
                .lastSeenAt(LocalDateTime.of(2026, 6, 18, 1, 2, 3))
                .routingChannel("realtime")
                .isRead(Boolean.FALSE)
                .createdAt(LocalDateTime.of(2026, 6, 18, 1, 2, 3))
                .updatedAt(LocalDateTime.of(2026, 6, 18, 1, 2, 4))
                .build();
    }

    private static ArbitrageAlertEvent arbitrageAlertEvent() {
        return ArbitrageAlertEvent.builder()
                .symbol("BTC-USDT")
                .detectedAt(1_780_000_003_000L)
                .highExchange("binance")
                .highPrice(new BigDecimal("92590.00"))
                .lowExchange("okx")
                .lowPrice(new BigDecimal("92460.00"))
                .spread(new BigDecimal("130.00"))
                .spreadPct(new BigDecimal("0.001406"))
                .durationMs(12_000L)
                .exchangeCount(4)
                .sourceType("cross_exchange_job")
                .sourceLabel("跨交易所套利作业")
                .build();
    }

    private static DepthEvent depthEvent() {
        return DepthEvent.builder()
                .symbol("BTC-USDT")
                .sourceSymbol("BTCUSDT")
                .exchange("binance")
                .eventTime(1_780_000_004_000L)
                .ingestTime(1_780_000_004_080L)
                .lastUpdateId(99887766L)
                .bids(List.of(
                        new OrderBookLevel(new BigDecimal("92580.00"), new BigDecimal("1.2500")),
                        new OrderBookLevel(new BigDecimal("92570.00"), new BigDecimal("2.5000"))))
                .asks(List.of(
                        new OrderBookLevel(new BigDecimal("92590.00"), new BigDecimal("1.1000")),
                        new OrderBookLevel(new BigDecimal("92600.00"), new BigDecimal("3.0000"))))
                .build();
    }

    private static void assertTopicSpecificFields(String topic, Object restored) {
        switch (topic) {
            case KafkaTopics.CRYPTO_TRADES, KafkaTopics.CRYPTO_TRADES_DWD -> {
                TradeEvent event = (TradeEvent) restored;
                assertEquals("BTC-USDT", event.getSymbol());
                assertEquals(new BigDecimal("92500.50000000"), event.getPrice());
                assertEquals(-2L, event.getClockSkewMs());
                assertEquals(TradeEvent.SCHEMA_ID, event.getSchemaVersion());
                assertNotNull(event.getEventId());
                assertNotNull(event.getIngestTime());
                assertEquals("SELL", event.getSide());
                assertEquals(0, new BigDecimal("11419.813878390")
                        .compareTo(event.getQuoteQuantity()));
            }
            case KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE -> {
                DqRejectedTradeEvent event = (DqRejectedTradeEvent) restored;
                assertEquals("NEGATIVE_PRICE", event.getReasonCode());
                assertEquals("{\"fixture\":true}", event.getRawEventJson());
            }
            case KafkaTopics.CRYPTO_TRADES_SUSPECT -> {
                DqSuspectEvent event = (DqSuspectEvent) restored;
                assertEquals("bybit", event.getSuspectSource());
                assertEquals(3.5714, event.getDeviationSigma());
            }
            case KafkaTopics.CRYPTO_KLINE -> {
                KlineData event = (KlineData) restored;
                assertEquals(LocalDateTime.of(2026, 6, 18, 1, 0), event.getOpenTime());
                assertEquals(new BigDecimal("92590.00"), event.getClose());
            }
            case KafkaTopics.CRYPTO_ALERTS -> {
                AlertRecord event = (AlertRecord) restored;
                assertEquals(AlertType.ARBITRAGE_OPPORTUNITY, event.getAlertType());
                assertEquals(AlertSeverity.HIGH, event.getSeverity());
                assertEquals("binance", event.getMetadata().get("maxExchange"));
            }
            case KafkaTopics.CRYPTO_ARBITRAGE -> {
                ArbitrageAlertEvent event = (ArbitrageAlertEvent) restored;
                assertEquals("okx", event.getLowExchange());
                assertEquals(new BigDecimal("0.001406"), event.getSpreadPct());
            }
            case KafkaTopics.CRYPTO_DEPTH -> {
                DepthEvent event = (DepthEvent) restored;
                assertEquals("binance", event.getExchange());
                assertEquals(new BigDecimal("92580.00"), event.bestBid());
                assertEquals(new BigDecimal("92590.00"), event.bestAsk());
            }
            default -> throw new AssertionError("No topic assertions for: " + topic);
        }
    }
}
