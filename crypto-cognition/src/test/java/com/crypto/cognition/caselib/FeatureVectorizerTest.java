package com.crypto.cognition.caselib;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link FeatureVectorizer} 单元测试类。
 * <p>
 * 测试 30 维量化技术特征提取器的计算逻辑，包括输入窗口门禁、无效行情拒绝及精确的维度验证。
 * </p>
 */
@DisplayName("FeatureVectorizer — 技术特征向量化生成器")
class FeatureVectorizerTest {

    private FeatureVectorizer vectorizer;

    @BeforeEach
    void setUp() {
        vectorizer = new FeatureVectorizer();
    }

    @Test
    @DisplayName("vectorize — 输入 K 线列表为空时拒绝计算")
    void testVectorizeWithEmptyInput() {
        assertThrows(IllegalArgumentException.class, () -> vectorizer.vectorize(Collections.emptyList()));
        assertThrows(IllegalArgumentException.class, () -> vectorizer.vectorize(null));
    }

    @Test
    @DisplayName("vectorize — 样本量不足时拒绝补齐")
    void testVectorizeWithInsufficientKlines() {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime baseTime = LocalDateTime.now();
        klines.add(createKline("BTC_USDT", baseTime.minusMinutes(1), 50000.0, 50100.0, 49950.0, 50050.0, 10.0, 20));
        klines.add(createKline("BTC_USDT", baseTime, 50050.0, 50200.0, 50000.0, 50150.0, 12.0, 25));

        assertThrows(IllegalArgumentException.class, () -> vectorizer.vectorize(klines));
    }

    @Test
    @DisplayName("vectorize — 价格为零的行情拒绝进入案例向量")
    void testVectorizeWithNaNAndInfinityProtection() {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime baseTime = LocalDateTime.now();
        // 构造 40 根全部价格为零、成交量与成交笔数为零的极端 K 线（会极大概率引发技术指标的除以零或无穷大）
        for (int i = 0; i < 40; i++) {
            klines.add(createKline("BTC_USDT", baseTime.minusMinutes(40 - i), 0.0, 0.0, 0.0, 0.0, 0.0, 0));
        }

        assertThrows(IllegalArgumentException.class, () -> vectorizer.vectorize(klines));
    }

    @Test
    @DisplayName("vectorize — 输入正常行情数据，验证 30 维向量维度和各项数值的正确性与合理性")
    void testVectorizeSuccess() {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime baseTime = LocalDateTime.now();
        double startPrice = 50000.0;
        // 构造 40 根带有一定波动和成交规律的真实 K 线，确保 RSI, MACD, BB, KDJ 指标能计算出不同非零结果
        for (int i = 0; i < 40; i++) {
            double change = (i % 2 == 0 ? 50.0 : -30.0) * (i / 10.0 + 1.0);
            double open = startPrice + (i * 20.0);
            double close = open + change;
            double high = Math.max(open, close) + 15.0;
            double low = Math.min(open, close) - 10.0;
            double volume = 5.0 + (i * 0.5);
            int trades = 10 + i;
            klines.add(createKline("BTC_USDT", baseTime.minusMinutes(40 - i), open, high, low, close, volume, trades));
        }

        double[] vector = vectorizer.vectorize(klines);
        assertNotNull(vector);
        assertEquals(30, vector.length);

        // 验证收益率维度非空且非零 (1, 3, 5, 10, 20 周期收益)
        assertTrue(Math.abs(vector[0]) > 0.0);
        assertTrue(Math.abs(vector[1]) > 0.0);

        // 验证成交量比率不为零
        assertTrue(vector[5] > 0.0);
        assertTrue(vector[6] > 0.0);

        // 验证平均每笔交易成交量 (第 30 维) 正确合理
        double expectedAvgTradeSize = klines.get(39).getVolume().doubleValue() / klines.get(39).getTrades();
        double expectedNormalizedAvgTradeSize = Math.tanh(expectedAvgTradeSize / klines.get(39).getClose().doubleValue());
        assertEquals(expectedNormalizedAvgTradeSize, vector[29], 1e-12);

        // 检验所有数据均未出现异常 NaN 或 Infinity
        for (int i = 0; i < vector.length; i++) {
            assertFalse(Double.isNaN(vector[i]), "第 " + i + " 维包含 NaN");
            assertFalse(Double.isInfinite(vector[i]), "第 " + i + " 维包含 Infinity");
        }
    }

    private KlineData createKline(String symbol, LocalDateTime time, double open, double high, double low, double close, double vol, int trades) {
        return KlineData.builder()
                .symbol(symbol)
                .interval("1m")
                .openTime(time)
                .closeTime(time.plusMinutes(1))
                .open(BigDecimal.valueOf(open))
                .high(BigDecimal.valueOf(high))
                .low(BigDecimal.valueOf(low))
                .close(BigDecimal.valueOf(close))
                .volume(BigDecimal.valueOf(vol))
                .quoteVolume(BigDecimal.valueOf(vol * close))
                .trades(trades)
                .build();
    }
}
