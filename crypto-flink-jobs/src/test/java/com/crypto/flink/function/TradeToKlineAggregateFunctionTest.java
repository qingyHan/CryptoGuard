package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class TradeToKlineAggregateFunctionTest {

    private TradeToKlineAggregateFunction fn;
    private static final long BASE_TIME = 1700000000000L;

    @BeforeEach
    void setUp() {
        fn = new TradeToKlineAggregateFunction();
    }

    @Test
    void createAccumulator_returnsEmptyAccumulator() {
        KlineAccumulator acc = fn.createAccumulator();
        assertNotNull(acc);
        assertNull(acc.getSymbol());
        assertEquals(0, acc.getTrades());
    }

    @Test
    void add_nullTrade_returnsUnchangedAccumulator() {
        KlineAccumulator acc = fn.createAccumulator();
        KlineAccumulator result = fn.add(null, acc);
        assertNull(result.getSymbol());
    }

    @Test
    void add_invalidTrade_returnsUnchangedAccumulator() {
        TradeEvent invalid = TradeEvent.builder()
                .symbol("BTC_USDT")
                .price(BigDecimal.ZERO)  // invalid: price must be > 0
                .quantity(new BigDecimal("0.1"))
                .eventTime(BASE_TIME)
                .tradeTime(BASE_TIME)
                .build();

        KlineAccumulator acc = fn.createAccumulator();
        KlineAccumulator result = fn.add(invalid, acc);
        assertNull(result.getSymbol());
    }

    @Test
    void add_singleTrade_setsAllFields() {
        TradeEvent trade = buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME);
        KlineAccumulator acc = fn.add(trade, fn.createAccumulator());

        assertEquals("BTC_USDT", acc.getSymbol());
        assertEquals(new BigDecimal("92000"), acc.getOpen());
        assertEquals(new BigDecimal("92000"), acc.getHigh());
        assertEquals(new BigDecimal("92000"), acc.getLow());
        assertEquals(new BigDecimal("92000"), acc.getClose());
        assertEquals(0, new BigDecimal("0.1").compareTo(acc.getVolume()));
        assertEquals(1, acc.getTrades());
    }

    @Test
    void add_multipleTrades_calculatesOHLCCorrectly() {
        KlineAccumulator acc = fn.createAccumulator();
        // Trade 1: price=92000
        acc = fn.add(buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME), acc);
        // Trade 2: price=92500 (new high)
        acc = fn.add(buildTrade("BTC_USDT", "92500", "0.2", BASE_TIME + 1000), acc);
        // Trade 3: price=91800 (new low)
        acc = fn.add(buildTrade("BTC_USDT", "91800", "0.15", BASE_TIME + 2000), acc);

        assertEquals(new BigDecimal("92000"), acc.getOpen());   // first trade
        assertEquals(new BigDecimal("92500"), acc.getHigh());   // max
        assertEquals(new BigDecimal("91800"), acc.getLow());    // min
        assertEquals(new BigDecimal("91800"), acc.getClose());  // last trade
        assertEquals(3, acc.getTrades());
        // volume = 0.1 + 0.2 + 0.15 = 0.45
        assertEquals(0, new BigDecimal("0.45").compareTo(acc.getVolume()));
    }

    @Test
    void add_outOfOrderTrades_usesEventTimeForOpenClose() {
        KlineAccumulator acc = fn.createAccumulator();
        // "Late" trade arrives first but has earliest event time
        acc = fn.add(buildTrade("BTC_USDT", "91500", "0.1", BASE_TIME + 5000), acc);
        // "Early" trade arrives second but has earlier event time
        acc = fn.add(buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME), acc);
        // "Latest" trade
        acc = fn.add(buildTrade("BTC_USDT", "91800", "0.1", BASE_TIME + 10000), acc);

        // Open should be from earliest event time (BASE_TIME) = 92000
        assertEquals(new BigDecimal("92000"), acc.getOpen());
        // Close should be from latest event time (BASE_TIME + 10000) = 91800
        assertEquals(new BigDecimal("91800"), acc.getClose());
    }

    @Test
    void sameMillisecondTradesProduceDeterministicOpenAndClose() {
        TradeEvent okx = TradeEvent.builder()
                .symbol("BTC_USDT")
                .sourceExchange("OKX")
                .sourceSymbol("BTC-USDT")
                .tradeId(20L)
                .price(new BigDecimal("92000"))
                .quantity(new BigDecimal("0.1"))
                .eventTime(BASE_TIME)
                .tradeTime(BASE_TIME)
                .build();
        TradeEvent binance = TradeEvent.builder()
                .symbol("BTC_USDT")
                .sourceExchange("BINANCE")
                .sourceSymbol("BTCUSDT")
                .tradeId(10L)
                .price(new BigDecimal("91000"))
                .quantity(new BigDecimal("0.1"))
                .eventTime(BASE_TIME)
                .tradeTime(BASE_TIME)
                .build();

        KlineAccumulator firstOrder = fn.createAccumulator();
        firstOrder = fn.add(okx, firstOrder);
        firstOrder = fn.add(binance, firstOrder);
        KlineAccumulator reverseOrder = fn.createAccumulator();
        reverseOrder = fn.add(binance, reverseOrder);
        reverseOrder = fn.add(okx, reverseOrder);

        assertEquals(firstOrder.getOpen(), reverseOrder.getOpen());
        assertEquals(firstOrder.getClose(), reverseOrder.getClose());
        assertEquals(new BigDecimal("91000"), firstOrder.getOpen());
        assertEquals(new BigDecimal("92000"), firstOrder.getClose());
    }

    @Test
    void replayWithoutPublishedEventIdUsesTheSameStableIdentity() {
        TradeEvent first = buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME);
        first.setBuyerOrderId(1001L);
        TradeEvent replay = buildTrade("BTC_USDT", "92000.00", "0.10", BASE_TIME);
        replay.setBuyerOrderId(1001L);
        replay.ensureCanonicalMetadata();
        TradeEvent otherOrder = buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME);
        otherOrder.setBuyerOrderId(1002L);

        KlineAccumulator acc = fn.createAccumulator();
        fn.add(first, acc);
        fn.add(replay, acc);
        fn.add(otherOrder, acc);

        assertEquals(2, acc.getTrades());
        assertEquals(0, new BigDecimal("0.2").compareTo(acc.getVolume()));
    }

    @Test
    void replayedTradeWithSameEventIdIsCountedOnce() {
        // C-01：上游事务回滚重放时，read_uncommitted 的下游会再次收到同一笔成交
        TradeEvent trade = TradeEvent.builder()
                .eventId("event-1")
                .sourceSymbol("BTC-USDT")
                .symbol("BTC_USDT")
                .sourceExchange("OKX")
                .tradeId(20L)
                .price(new BigDecimal("92000"))
                .quantity(new BigDecimal("0.1"))
                .eventTime(BASE_TIME)
                .tradeTime(BASE_TIME)
                .build();

        KlineAccumulator acc = fn.createAccumulator();
        acc = fn.add(trade, acc);
        acc = fn.add(okxTrade("event-1", 20L), acc);

        assertEquals(1, acc.getTrades());
        assertEquals(0, new BigDecimal("0.1").compareTo(acc.getVolume()));
        assertEquals(0, new BigDecimal("9200.0").compareTo(acc.getQuoteVolume()));
    }

    @Test
    void distinctEventIdsAreAllCounted() {
        TradeEvent first = okxTrade("event-1", 20L);
        TradeEvent second = okxTrade("event-2", 21L);

        KlineAccumulator acc = fn.add(second, fn.add(first, fn.createAccumulator()));

        assertEquals(2, acc.getTrades());
        assertEquals(0, new BigDecimal("0.2").compareTo(acc.getVolume()));
    }

    private static TradeEvent okxTrade(String eventId, long tradeId) {
        return TradeEvent.builder()
                .eventId(eventId).symbol("BTC_USDT").sourceExchange("OKX").sourceSymbol("BTC-USDT").tradeId(tradeId)
                .price(new BigDecimal("92000")).quantity(new BigDecimal("0.1"))
                .eventTime(BASE_TIME).tradeTime(BASE_TIME).build();
    }

    @Test
    void getResult_emptyAccumulator_returnsZeroFields() {
        KlineData result = fn.getResult(fn.createAccumulator());
        assertEquals(BigDecimal.ZERO, result.getOpen());
        assertEquals(BigDecimal.ZERO, result.getHigh());
        assertEquals(BigDecimal.ZERO, result.getLow());
        assertEquals(BigDecimal.ZERO, result.getClose());
        assertEquals(BigDecimal.ZERO, result.getVolume());
        assertEquals(0, result.getTrades());
    }

    @Test
    void getResult_populatedAccumulator_returnsCorrectKline() {
        KlineAccumulator acc = fn.createAccumulator();
        acc = fn.add(buildTrade("ETH_USDT", "3500", "1.5", BASE_TIME), acc);
        acc = fn.add(buildTrade("ETH_USDT", "3600", "2.0", BASE_TIME + 1000), acc);

        KlineData kline = fn.getResult(acc);
        assertEquals("ETH_USDT", kline.getSymbol());
        assertEquals(new BigDecimal("3500"), kline.getOpen());
        assertEquals(new BigDecimal("3600"), kline.getHigh());
        assertEquals(new BigDecimal("3500"), kline.getLow());
        assertEquals(new BigDecimal("3600"), kline.getClose());
        assertEquals(2, kline.getTrades());
    }

    @Test
    void merge_twoAccumulators_combinesCorrectly() {
        KlineAccumulator a = fn.createAccumulator();
        a = fn.add(buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME), a);
        a = fn.add(buildTrade("BTC_USDT", "93000", "0.2", BASE_TIME + 1000), a);

        KlineAccumulator b = fn.createAccumulator();
        b = fn.add(buildTrade("BTC_USDT", "91000", "0.3", BASE_TIME + 2000), b);
        b = fn.add(buildTrade("BTC_USDT", "91500", "0.4", BASE_TIME + 3000), b);

        KlineAccumulator merged = fn.merge(a, b);

        assertEquals("BTC_USDT", merged.getSymbol());
        assertEquals(new BigDecimal("92000"), merged.getOpen());   // earliest event time
        assertEquals(new BigDecimal("93000"), merged.getHigh());   // max across both
        assertEquals(new BigDecimal("91000"), merged.getLow());    // min across both
        assertEquals(new BigDecimal("91500"), merged.getClose());  // latest event time
        assertEquals(4, merged.getTrades());
        // volume: 0.1 + 0.2 + 0.3 + 0.4 = 1.0
        assertEquals(0, new BigDecimal("1.0").compareTo(merged.getVolume()));
    }

    @Test
    void merge_oneEmptyAccumulator_returnsOther() {
        KlineAccumulator empty = fn.createAccumulator();
        KlineAccumulator filled = fn.createAccumulator();
        filled = fn.add(buildTrade("BTC_USDT", "92000", "0.1", BASE_TIME), filled);

        KlineAccumulator result = fn.merge(empty, filled);
        assertEquals("BTC_USDT", result.getSymbol());
        assertEquals(new BigDecimal("92000"), result.getOpen());
    }

    @Test
    void quoteVolume_calculatedCorrectly() {
        KlineAccumulator acc = fn.createAccumulator();
        // price=100, quantity=2 → quoteVolume = 200
        acc = fn.add(buildTrade("BTC_USDT", "100", "2", BASE_TIME), acc);
        // price=150, quantity=3 → quoteVolume += 450 = 650
        acc = fn.add(buildTrade("BTC_USDT", "150", "3", BASE_TIME + 1000), acc);

        assertEquals(0, new BigDecimal("650").compareTo(acc.getQuoteVolume()));
    }

    private TradeEvent buildTrade(String symbol, String price, String quantity, long eventTime) {
        return TradeEvent.builder()
                .symbol(symbol)
                .sourceExchange("TEST")
                .sourceSymbol(symbol)
                .price(new BigDecimal(price))
                .quantity(new BigDecimal(quantity))
                .eventTime(eventTime)
                .tradeTime(eventTime)
                .build();
    }
}
