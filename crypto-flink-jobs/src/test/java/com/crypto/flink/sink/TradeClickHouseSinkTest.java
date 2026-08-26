package com.crypto.flink.sink;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeClickHouseSinkTest {

    @Test
    void acceptsTheLargestClickHouseUInt32LatencyWithoutIntOverflow() {
        TradeEvent event = validEvent(0xFFFF_FFFFL);

        assertTrue(TradeClickHouseSink.TradeClickHouseSinkWriter.isPersistable(event));
    }

    @Test
    void rejectsLatencyThatCannotBeStoredAsClickHouseUInt32() {
        TradeEvent event = validEvent(0x1_0000_0000L);

        assertFalse(TradeClickHouseSink.TradeClickHouseSinkWriter.isPersistable(event));
    }

    @Test
    void rejectsPriceScaleThatClickHouseWouldSilentlyTruncate() {
        TradeEvent event = validEvent(120L, new BigDecimal("65000.123456789"));

        assertFalse(TradeClickHouseSink.TradeClickHouseSinkWriter.isPersistable(event));
    }

    @Test
    void rejectsDqScoreScaleThatClickHouseWouldSilentlyTruncate() {
        TradeEvent event = validEvent(120L, new BigDecimal("65000.12"), new BigDecimal("0.12345"));

        assertFalse(TradeClickHouseSink.TradeClickHouseSinkWriter.isPersistable(event));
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
