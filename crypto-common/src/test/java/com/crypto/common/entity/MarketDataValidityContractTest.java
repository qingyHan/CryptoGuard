package com.crypto.common.entity;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarketDataValidityContractTest {

    @Test
    void klineValidityShouldRejectMalformedMarketValues() {
        KlineData valid = KlineData.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .openTime(LocalDateTime.of(2026, 1, 1, 0, 0))
                .closeTime(LocalDateTime.of(2026, 1, 1, 0, 1))
                .open(new BigDecimal("100"))
                .high(new BigDecimal("110"))
                .low(new BigDecimal("90"))
                .close(new BigDecimal("105"))
                .volume(BigDecimal.ONE)
                .quoteVolume(new BigDecimal("100"))
                .trades(1)
                .build();

        assertTrue(valid.isValid());
        assertFalse(copyWith(valid, "   ", null, null, null).isValid());

        valid.setHigh(new BigDecimal("89"));
        assertFalse(valid.isValid());
        valid.setHigh(new BigDecimal("110"));
        valid.setVolume(new BigDecimal("-1"));
        assertFalse(valid.isValid());
    }

    @Test
    void depthValidityShouldRequirePositiveTimestampAndLevel() {
        DepthEvent valid = DepthEvent.builder()
                .symbol("BTC-USDT")
                .exchange("binance")
                .eventTime(1_700_000_000_000L)
                .bids(List.of(new OrderBookLevel(new BigDecimal("100"), BigDecimal.ONE)))
                .asks(List.of(new OrderBookLevel(new BigDecimal("101"), BigDecimal.ONE)))
                .build();

        assertTrue(valid.isValid());
        valid.setEventTime(0L);
        assertFalse(valid.isValid());
        valid.setEventTime(1_700_000_000_000L);
        valid.setBids(List.of(new OrderBookLevel(BigDecimal.ZERO, BigDecimal.ONE)));
        valid.setAsks(List.of(new OrderBookLevel(null, BigDecimal.ONE)));
        assertFalse(valid.isValid());
    }

    private KlineData copyWith(KlineData source, String symbol, BigDecimal high, BigDecimal low, BigDecimal close) {
        return KlineData.builder()
                .symbol(symbol)
                .interval(source.getInterval())
                .openTime(source.getOpenTime())
                .closeTime(source.getCloseTime())
                .open(source.getOpen())
                .high(high == null ? source.getHigh() : high)
                .low(low == null ? source.getLow() : low)
                .close(close == null ? source.getClose() : close)
                .volume(source.getVolume())
                .quoteVolume(source.getQuoteVolume())
                .trades(source.getTrades())
                .build();
    }
}
