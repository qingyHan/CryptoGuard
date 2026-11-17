package com.crypto.flink.sink;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.job.TradeIngestJob;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeClickHouseSinkTest {

    @Test
    void acceptsTheLargestClickHouseUInt32LatencyWithoutIntOverflow() {
        TradeEvent event = validEvent(0xFFFF_FFFFL);

        assertTrue(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void rejectsLatencyThatCannotBeStoredAsClickHouseUInt32() {
        TradeEvent event = validEvent(0x1_0000_0000L);

        assertFalse(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void roundsPriceScaleToClickHouseStoragePrecision() {
        TradeEvent event = validEvent(120L, new BigDecimal("65000.123456789"));

        assertTrue(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void acceptsDqScoreWithAdditionalPrecision() {
        TradeEvent event = validEvent(120L, new BigDecimal("65000.12"), new BigDecimal("0.12345"));

        assertTrue(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void tradeIdForStorageFallsBackToSourceTradeIdForNonNumericExchangeIds() {
        TradeEvent numeric = TradeEvent.builder().tradeId(987654321L).sourceTradeId("987654321").build();
        TradeEvent bybitUuid = TradeEvent.builder()
                .sourceExchange("BYBIT")
                .sourceTradeId("20f43950-d8dd-5b31-9112-a178eb6023af")
                .build();
        TradeEvent missing = TradeEvent.builder().sourceTradeId("  ").build();

        assertEquals("987654321", TradeClickHouseSink.tradeIdForStorage(numeric));
        assertEquals("20f43950-d8dd-5b31-9112-a178eb6023af", TradeClickHouseSink.tradeIdForStorage(bybitUuid));
        assertEquals("", TradeClickHouseSink.tradeIdForStorage(missing));
    }

    @Test
    void invalidTradesAreWrappedIntoReplayableDlqEnvelopes() {
        TradeEvent event = validEvent(0x1_0000_0000L);
        event.setSourceExchange("BYBIT");
        event.setSourceSymbol("BTCUSDT");
        event.setSourceTradeId("20f43950-d8dd-5b31-9112-a178eb6023af");

        String dlqJson = TradeIngestJob.toDlqEnvelopeJson(event, 1_710_000_005_000L);
        TradeDlqEnvelope envelope = JsonUtil.fromJsonOrThrow(dlqJson, TradeDlqEnvelope.class);

        assertTrue(envelope.isReplayable(KafkaTopics.CRYPTO_TRADES));
        assertEquals("BTC-USDT", envelope.getOriginalKey());
        assertEquals(TradeEvent.stableEventId(event), envelope.getEventId());
        TradeEvent payload = JsonUtil.fromJsonOrThrow(envelope.getPayload(), TradeEvent.class);
        assertEquals("20f43950-d8dd-5b31-9112-a178eb6023af", payload.getSourceTradeId());
    }

    private static TradeEvent validEvent(long latencyMs) {
        return validEvent(latencyMs, new BigDecimal("65000.12"));
    }

    private static TradeEvent validEvent(long latencyMs, BigDecimal price) {
        return validEvent(latencyMs, price, null);
    }

    private static TradeEvent validEvent(long latencyMs, BigDecimal price, BigDecimal dqScore) {
        return TradeEvent.builder()
                .symbol("BTC-USDT")
                .eventTime(1_710_000_000_000L)
                .tradeTime(1_710_000_000_000L)
                .price(price)
                .quantity(new BigDecimal("0.05"))
                .latencyMs(latencyMs)
                .dqScore(dqScore)
                .build();
    }
}
