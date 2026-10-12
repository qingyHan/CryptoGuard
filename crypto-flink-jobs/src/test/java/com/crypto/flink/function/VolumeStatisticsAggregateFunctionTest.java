package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import org.apache.flink.api.java.tuple.Tuple4;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class VolumeStatisticsAggregateFunctionTest {

    private VolumeStatisticsAggregateFunction fn;
    private static final long BASE_TIME = 1700000000000L;

    @BeforeEach
    void setUp() {
        fn = new VolumeStatisticsAggregateFunction();
    }

    @Test
    void createAccumulator_returnsZeroCountAndVolume() {
        VolumeAccumulator acc = fn.createAccumulator();
        assertNotNull(acc);
        assertNull(acc.getSymbol());
        assertEquals(0L, acc.getTradeCount());
        assertEquals(BigDecimal.ZERO, acc.getTotalVolume());
    }

    @Test
    void add_nullTrade_returnsUnchanged() {
        VolumeAccumulator acc = fn.createAccumulator();
        VolumeAccumulator result = fn.add(null, acc);
        assertEquals(0L, result.getTradeCount());
    }

    @Test
    void add_invalidTrade_returnsUnchanged() {
        // price = 0 → invalid
        TradeEvent invalid = TradeEvent.builder()
                .symbol("BTC_USDT").price(BigDecimal.ZERO)
                .quantity(new BigDecimal("1")).eventTime(BASE_TIME).tradeTime(BASE_TIME)
                .build();

        VolumeAccumulator acc = fn.createAccumulator();
        VolumeAccumulator result = fn.add(invalid, acc);
        assertEquals(0L, result.getTradeCount());
    }

    @Test
    void add_singleTrade_updatesFields() {
        // price=100, quantity=2 → amount=200
        TradeEvent trade = buildTrade("BTC_USDT", "100", "2");

        VolumeAccumulator acc = fn.add(trade, fn.createAccumulator());

        assertEquals("BTC_USDT", acc.getSymbol());
        assertEquals(1L, acc.getTradeCount());
        assertEquals(0, new BigDecimal("200").compareTo(acc.getTotalVolume()));
        assertEquals(0, new BigDecimal("200").compareTo(acc.getMaxTradeAmount()));
        assertEquals(0, new BigDecimal("200").compareTo(acc.getMinTradeAmount()));
    }

    @Test
    void add_multipleTrades_accumulatesCorrectly() {
        VolumeAccumulator acc = fn.createAccumulator();
        // Trade 1: 100*2 = 200
        acc = fn.add(buildTrade("BTC_USDT", "100", "2"), acc);
        // Trade 2: 150*3 = 450
        acc = fn.add(buildTrade("BTC_USDT", "150", "3"), acc);
        // Trade 3: 50*1 = 50
        acc = fn.add(buildTrade("BTC_USDT", "50", "1"), acc);

        assertEquals(3L, acc.getTradeCount());
        // total = 200 + 450 + 50 = 700
        assertEquals(0, new BigDecimal("700").compareTo(acc.getTotalVolume()));
        assertEquals(0, new BigDecimal("450").compareTo(acc.getMaxTradeAmount()));
        assertEquals(0, new BigDecimal("50").compareTo(acc.getMinTradeAmount()));
    }

    @Test
    void getResult_returnsCorrectAvgVolume() {
        VolumeAccumulator acc = fn.createAccumulator();
        acc = fn.add(buildTrade("BTC_USDT", "100", "1"), acc);  // amount=100
        acc = fn.add(buildTrade("BTC_USDT", "200", "1"), acc);  // amount=200

        Tuple4<String, BigDecimal, BigDecimal, Long> result = fn.getResult(acc);

        assertEquals("BTC_USDT", result.f0);
        assertEquals(0, new BigDecimal("300").compareTo(result.f1));     // totalVolume
        assertEquals(0, new BigDecimal("150.00000000").compareTo(result.f2)); // avgVolume = 300/2
        assertEquals(2L, result.f3);                                     // tradeCount
    }

    @Test
    void getResult_emptyAccumulator_returnsZeroAvg() {
        Tuple4<String, BigDecimal, BigDecimal, Long> result = fn.getResult(fn.createAccumulator());

        assertNull(result.f0);
        assertEquals(BigDecimal.ZERO, result.f1);
        assertEquals(BigDecimal.ZERO, result.f2);
        assertEquals(0L, result.f3);
    }

    @Test
    void merge_twoAccumulators_combinesVolumesAndCounts() {
        VolumeAccumulator a = fn.createAccumulator();
        a = fn.add(buildTrade("BTC_USDT", "100", "1"), a);   // amount=100
        a = fn.add(buildTrade("BTC_USDT", "200", "1"), a);   // amount=200

        VolumeAccumulator b = fn.createAccumulator();
        b = fn.add(buildTrade("BTC_USDT", "300", "1"), b);   // amount=300

        VolumeAccumulator merged = fn.merge(a, b);

        assertEquals(3L, merged.getTradeCount());
        assertEquals(0, new BigDecimal("600").compareTo(merged.getTotalVolume()));
        assertEquals(0, new BigDecimal("300").compareTo(merged.getMaxTradeAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(merged.getMinTradeAmount()));
    }

    @Test
    void merge_emptyWithFilled_preservesFilled() {
        VolumeAccumulator empty = fn.createAccumulator();
        VolumeAccumulator filled = fn.createAccumulator();
        filled = fn.add(buildTrade("ETH_USDT", "3500", "2"), filled);

        VolumeAccumulator merged = fn.merge(empty, filled);
        assertEquals("ETH_USDT", merged.getSymbol());
        assertEquals(1L, merged.getTradeCount());
    }

    private TradeEvent buildTrade(String symbol, String price, String quantity) {
        return TradeEvent.builder()
                .symbol(symbol)
                .sourceExchange("TEST")
                .sourceSymbol(symbol)
                .price(new BigDecimal(price))
                .quantity(new BigDecimal(quantity))
                .eventTime(BASE_TIME)
                .tradeTime(BASE_TIME)
                .build();
    }
}
