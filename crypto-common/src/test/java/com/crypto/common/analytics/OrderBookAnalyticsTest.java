package com.crypto.common.analytics;

import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderBookAnalyticsTest {

    private OrderBookLevel lv(String price, String qty) {
        return new OrderBookLevel(new BigDecimal(price), new BigDecimal(qty));
    }

    /** 买一 100、卖一 101，对称两档。中间价 100.5。 */
    private DepthEvent book() {
        return DepthEvent.builder()
                .symbol("BTC-USDT").exchange("binance").eventTime(1L)
                .bids(List.of(lv("100", "2"), lv("99", "5")))   // 降序
                .asks(List.of(lv("101", "2"), lv("102", "5")))  // 升序
                .build();
    }

    private void assertBdEquals(String expected, BigDecimal actual) {
        assertTrue(actual != null && actual.compareTo(new BigDecimal(expected)) == 0,
                "expected " + expected + " but was " + actual);
    }

    @Test
    void walkTheBook_buy_withinFirstLevel() {
        // 买 1.5（< 卖一 2）→ 全在 101 成交，VWAP=101
        var fill = OrderBookAnalytics.walkTheBook(book(), OrderBookAnalytics.Side.BUY, new BigDecimal("1.5"));
        assertTrue(fill.fullyFilled());
        assertBdEquals("1.5", fill.filledBaseQty());
        assertBdEquals("101", fill.avgFillPrice());
        assertEquals(1, fill.levelsConsumed());
        assertBdEquals("151.5", fill.quoteSpent());
        // 滑点 vs mid 100.5：(101-100.5)/100.5
        assertEquals(0.0049751, fill.slippageVsMid().doubleValue(), 1e-6);
    }

    @Test
    void walkTheBook_buy_crossesTwoLevels_vwap() {
        // 买 4：吃 101×2 + 102×2 → VWAP = (202+204)/4 = 101.5
        var fill = OrderBookAnalytics.walkTheBook(book(), OrderBookAnalytics.Side.BUY, new BigDecimal("4"));
        assertTrue(fill.fullyFilled());
        assertEquals(2, fill.levelsConsumed());
        assertBdEquals("101.5", fill.avgFillPrice());
    }

    @Test
    void walkTheBook_sell_crossesBids() {
        // 卖 4：吃 100×2 + 99×2 → VWAP = 99.5；卖便宜=正滑点 (100.5-99.5)/100.5
        var fill = OrderBookAnalytics.walkTheBook(book(), OrderBookAnalytics.Side.SELL, new BigDecimal("4"));
        assertBdEquals("99.5", fill.avgFillPrice());
        assertEquals(0.0099502, fill.slippageVsMid().doubleValue(), 1e-6);
    }

    @Test
    void walkTheBook_insufficientDepth_partialFill() {
        // 买 100（簿仅 2+5=7）→ 部分成交 7
        var fill = OrderBookAnalytics.walkTheBook(book(), OrderBookAnalytics.Side.BUY, new BigDecimal("100"));
        assertFalse(fill.fullyFilled());
        assertBdEquals("7", fill.filledBaseQty());
        assertEquals(2, fill.levelsConsumed());
    }

    @Test
    void invalidNonPositivePriceLevelsAreIgnored() {
        DepthEvent depth = book();
        depth.setAsks(List.of(
                new OrderBookLevel(BigDecimal.ZERO, BigDecimal.ONE),
                new OrderBookLevel(new BigDecimal("101"), BigDecimal.ONE)));

        var fill = OrderBookAnalytics.walkTheBook(depth, OrderBookAnalytics.Side.BUY, BigDecimal.ONE);

        assertBdEquals("101", fill.avgFillPrice());
        assertBdEquals("101", fill.quoteSpent());
    }

    @Test
    void walkTheBookByQuote_buy() {
        // 预算 151.5 USDT 买：151.5/101 = 1.5
        var fill = OrderBookAnalytics.walkTheBookByQuote(book(), OrderBookAnalytics.Side.BUY, new BigDecimal("151.5"));
        assertNull(fill.requestedBaseQty());
        assertBdEquals("1.5", fill.filledBaseQty());
        assertBdEquals("101", fill.avgFillPrice());
        assertTrue(fill.fullyFilled());
    }

    @Test
    void spreadAndRelativeSpread() {
        assertBdEquals("1", OrderBookAnalytics.spread(book())); // 101-100
        assertEquals(0.0099502, OrderBookAnalytics.relativeSpread(book()).doubleValue(), 1e-6);
    }

    @Test
    void imbalance_symmetricBookNearMid_isZero() {
        // ±1% 内：bids 仅 100(2)、asks 仅 101(2) → 0
        assertBdEquals("0", OrderBookAnalytics.imbalance(book(), new BigDecimal("0.01")));
    }

    @Test
    void imbalance_buyPressure_positive() {
        DepthEvent skewed = DepthEvent.builder()
                .symbol("BTC-USDT").exchange("binance").eventTime(1L)
                .bids(List.of(lv("100", "10")))
                .asks(List.of(lv("101", "1")))
                .build();
        // (10-1)/(10+1) ≈ 0.818
        assertEquals(0.8181818, OrderBookAnalytics.imbalance(skewed, new BigDecimal("0.02")).doubleValue(), 1e-6);
    }

    @Test
    void depthWithin_sumsQtyOnSideWithinPct() {
        // BUY 侧 ±2%：上界 102.51 → asks 101(2)+102(5)=7
        assertBdEquals("7", OrderBookAnalytics.depthWithin(book(), OrderBookAnalytics.Side.BUY, new BigDecimal("0.02")));
        // SELL 侧 ±2%：下界 98.49 → bids 100(2)+99(5)=7
        assertBdEquals("7", OrderBookAnalytics.depthWithin(book(), OrderBookAnalytics.Side.SELL, new BigDecimal("0.02")));
    }

    @Test
    void nullAndEmptyGuards() {
        assertNull(OrderBookAnalytics.spread(null));
        assertFalse(OrderBookAnalytics.walkTheBook(null, OrderBookAnalytics.Side.BUY, BigDecimal.ONE).fullyFilled());
        assertNull(OrderBookAnalytics.walkTheBook(book(), OrderBookAnalytics.Side.BUY, BigDecimal.ZERO).avgFillPrice());
        DepthEvent oneSided = DepthEvent.builder().symbol("X-Y").exchange("binance")
                .bids(List.of(lv("100", "1"))).build();
        assertNull(OrderBookAnalytics.spread(oneSided));        // 无 asks
        assertNull(OrderBookAnalytics.relativeSpread(oneSided));
    }
}
