package com.crypto.common.analytics;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TechnicalIndicators 单元测试
 */
@DisplayName("TechnicalIndicators — 技术分析指标计算")
class TechnicalIndicatorsTest {

    /**
     * 构建模拟 KlineData
     */
    private KlineData kline(double open, double high, double low, double close, double volume) {
        KlineData k = new KlineData();
        k.setOpen(BigDecimal.valueOf(open));
        k.setHigh(BigDecimal.valueOf(high));
        k.setLow(BigDecimal.valueOf(low));
        k.setClose(BigDecimal.valueOf(close));
        k.setVolume(BigDecimal.valueOf(volume));
        return k;
    }

    private List<KlineData> generateSampleKlines(int count) {
        List<KlineData> klines = new ArrayList<>();
        double basePrice = 100.0;
        for (int i = 0; i < count; i++) {
            double offset = Math.sin(i * 0.5) * 5;
            double close = basePrice + offset;
            double high = close + 2;
            double low = close - 2;
            double open = close - 1;
            klines.add(kline(open, high, low, close, 1000 + i * 10));
        }
        return klines;
    }

    // ========== RSI ==========

    @Test
    @DisplayName("calculateRSI: 数据不足返回50.0")
    void rsi_insufficientData_returns50() {
        List<KlineData> klines = generateSampleKlines(3);
        double rsi = TechnicalIndicators.calculateRSI(klines, 14);
        assertEquals(50.0, rsi);
    }

    @Test
    @DisplayName("calculateRSI: 正常计算返回0-100范围")
    void rsi_normalData_inRange() {
        List<KlineData> klines = generateSampleKlines(30);
        double rsi = TechnicalIndicators.calculateRSI(klines, 14);
        assertTrue(rsi >= 0 && rsi <= 100, "RSI should be in [0, 100], got: " + rsi);
    }

    @Test
    @DisplayName("calculateRSI: 持续上涨 → RSI高")
    void rsi_allUp_high() {
        List<KlineData> klines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            double price = 100 + i * 2;
            klines.add(kline(price - 1, price + 1, price - 2, price, 1000));
        }
        double rsi = TechnicalIndicators.calculateRSI(klines, 14);
        assertTrue(rsi > 70, "RSI for uptrend should be > 70, got: " + rsi);
    }

    @Test
    @DisplayName("calculateRSI: 完全横盘应为中性 50")
    void calculateRsiFlatSeriesReturnsNeutral() {
        List<KlineData> klines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            klines.add(kline(100, 100, 100, 100, 1000));
        }

        assertEquals(50.0, TechnicalIndicators.calculateRSI(klines, 14));
    }

    // ========== SMA ==========

    @Test
    @DisplayName("calculateSMA: 正常计算")
    void sma_normalData() {
        List<KlineData> klines = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            klines.add(kline(i, i + 1, i - 1, i * 10, 100));  // close: 10, 20, 30, 40, 50
        }
        BigDecimal sma = TechnicalIndicators.calculateSMA(klines, 5);
        assertNotNull(sma);
        // SMA(5) of close = (10+20+30+40+50)/5 = 30
        assertEquals(0, sma.compareTo(BigDecimal.valueOf(30)));
    }

    @Test
    @DisplayName("calculateSMA: 数据不足时仍返回结果")
    void sma_insufficientData_returnsResult() {
        List<KlineData> klines = generateSampleKlines(2);
        BigDecimal sma = TechnicalIndicators.calculateSMA(klines, 5);
        assertNotNull(sma);
    }

    // ========== MACD ==========

    @Test
    @DisplayName("calculateMACD: 数据不足 period 时仍返回结果")
    void macd_insufficientData_returnsResult() {
        List<KlineData> klines = generateSampleKlines(10);
        assertNotNull(TechnicalIndicators.calculateMACD(klines));
    }

    @Test
    @DisplayName("calculateMACD: 正常计算返回非null结果")
    void macd_normalData_returnsResult() {
        List<KlineData> klines = generateSampleKlines(40);
        TechnicalIndicators.MACDResult result = TechnicalIndicators.calculateMACD(klines);
        assertNotNull(result);
        assertNotNull(result.dif());
        assertNotNull(result.dea());
        assertNotNull(result.macd());
        assertNotNull(result.signal());
    }

    // ========== Bollinger Bands ==========

    @Test
    @DisplayName("calculateBollingerBands: 正常计算 upper > middle > lower")
    void bollingerBands_normalData() {
        List<KlineData> klines = generateSampleKlines(25);
        TechnicalIndicators.BollingerBandsResult bb = TechnicalIndicators.calculateBollingerBands(klines, 20, 2.0, BigDecimal.valueOf(105));
        assertNotNull(bb);
        assertTrue(bb.getUpper().compareTo(bb.getMiddle()) > 0, "Upper should be > middle");
        assertTrue(bb.getMiddle().compareTo(bb.getLower()) > 0, "Middle should be > lower");
        assertTrue(bb.getBandwidth().compareTo(BigDecimal.ZERO) >= 0, "Bandwidth should be non-negative");
    }

    // ========== KDJ ==========

    @Test
    @DisplayName("calculateKDJ: 正常计算K/D/J在合理范围")
    void kdj_normalData() {
        List<KlineData> klines = generateSampleKlines(20);
        TechnicalIndicators.KDJResult kdj = TechnicalIndicators.calculateKDJ(klines, 9);
        assertNotNull(kdj);
        assertTrue(kdj.k().compareTo(BigDecimal.ZERO) >= 0 && kdj.k().compareTo(BigDecimal.valueOf(100)) <= 0, "K should be [0,100]");
        assertTrue(kdj.d().compareTo(BigDecimal.ZERO) >= 0 && kdj.d().compareTo(BigDecimal.valueOf(100)) <= 0, "D should be [0,100]");
        assertNotNull(kdj.signal());
    }

    // ========== VWAP ==========

    @Test
    @DisplayName("calculateVWAP: 正常计算返回合理值")
    void vwap_normalData() {
        List<KlineData> klines = generateSampleKlines(10);
        BigDecimal vwap = TechnicalIndicators.calculateVWAP(klines);
        assertNotNull(vwap);
        assertTrue(vwap.compareTo(BigDecimal.ZERO) > 0, "VWAP should be positive");
    }

    @Test
    @DisplayName("calculateVWAP: 空列表返回ZERO")
    void vwap_empty_returnsZero() {
        BigDecimal vwap = TechnicalIndicators.calculateVWAP(Collections.emptyList());
        assertEquals(0, vwap.compareTo(BigDecimal.ZERO));
    }

    // ========== ATR ==========

    @Test
    @DisplayName("calculateATR: 正常计算返回正值")
    void atr_normalData() {
        List<KlineData> klines = generateSampleKlines(20);
        BigDecimal atr = TechnicalIndicators.calculateATR(klines, 14);
        assertNotNull(atr);
        assertTrue(atr.compareTo(BigDecimal.ZERO) > 0, "ATR should be positive");
    }

    // ========== OBV ==========

    @Test
    @DisplayName("calculateOBV: 正常计算")
    void obv_normalData() {
        List<KlineData> klines = generateSampleKlines(10);
        BigDecimal obv = TechnicalIndicators.calculateOBV(klines);
        assertNotNull(obv);
    }

    @Test
    @DisplayName("calculateOBV: 数据不足返回ZERO")
    void obv_insufficientData_returnsZero() {
        List<KlineData> klines = generateSampleKlines(1);
        BigDecimal obv = TechnicalIndicators.calculateOBV(klines);
        assertEquals(0, obv.compareTo(BigDecimal.ZERO));
    }

    // ========== EMA ==========

    @Test
    @DisplayName("calculateEMA: 正常计算")
    void ema_normalData() {
        List<BigDecimal> prices = List.of(
                BigDecimal.valueOf(10), BigDecimal.valueOf(11),
                BigDecimal.valueOf(12), BigDecimal.valueOf(13),
                BigDecimal.valueOf(14));
        BigDecimal ema = TechnicalIndicators.calculateEMA(prices, 3);
        assertNotNull(ema);
        // EMA should be weighted toward recent values, so closer to 14 than to 10
        assertTrue(ema.compareTo(BigDecimal.valueOf(12)) > 0);
    }

    // ========== Edge cases ==========

    @Test
    @DisplayName("所有指标: null输入不抛异常")
    void allIndicators_nullInput_noException() {
        assertNotNull(TechnicalIndicators.calculateMACD(null));
        assertNotNull(TechnicalIndicators.calculateBollingerBands(null, 20, 2.0, BigDecimal.ZERO));
        assertNotNull(TechnicalIndicators.calculateKDJ(null, 9));
        assertEquals(50.0, TechnicalIndicators.calculateRSI(null, 14));
    }

    @Test
    @DisplayName("所有指标: 空列表不抛异常")
    void allIndicators_emptyList_noException() {
        List<KlineData> empty = Collections.emptyList();
        assertNotNull(TechnicalIndicators.calculateMACD(empty));
        assertNotNull(TechnicalIndicators.calculateBollingerBands(empty, 20, 2.0, BigDecimal.ZERO));
        assertNotNull(TechnicalIndicators.calculateKDJ(empty, 9));
        assertEquals(50.0, TechnicalIndicators.calculateRSI(empty, 14));
    }
}
