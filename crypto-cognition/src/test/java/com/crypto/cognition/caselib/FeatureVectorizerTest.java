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
 * 测试 30 维量化技术特征提取器的计算逻辑，包括输入空防退回、少样本自动对齐补齐、NaN/Infinity 健壮防护及精确的维度验证。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@DisplayName("FeatureVectorizer — 技术特征向量化生成器")
class FeatureVectorizerTest {

    private FeatureVectorizer vectorizer;

    @BeforeEach
    void setUp() {
        vectorizer = new FeatureVectorizer();
    }

    @Test
    @DisplayName("vectorize — 输入 K 线列表为空时，返回全零默认特征向量")
    void testVectorizeWithEmptyInput() {
        double[] emptyVector = vectorizer.vectorize(Collections.emptyList());
        assertNotNull(emptyVector);
        assertEquals(30, emptyVector.length);
        for (double val : emptyVector) {
            assertEquals(0.0, val);
        }

        double[] nullVector = vectorizer.vectorize(null);
        assertNotNull(nullVector);
        assertEquals(30, nullVector.length);
        for (double val : nullVector) {
            assertEquals(0.0, val);
        }
    }

    @Test
    @DisplayName("vectorize — 样本量严重不足时（比如只有 2 根 K 线），能够利用首条记录平滑对齐补齐")
    void testVectorizeWithInsufficientKlines() {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime baseTime = LocalDateTime.now();
        klines.add(createKline("BTC_USDT", baseTime.minusMinutes(1), 50000.0, 50100.0, 49950.0, 50050.0, 10.0, 20));
        klines.add(createKline("BTC_USDT", baseTime, 50050.0, 50200.0, 50000.0, 50150.0, 12.0, 25));

        double[] vector = vectorizer.vectorize(klines);
        assertNotNull(vector);
        assertEquals(30, vector.length);

        // 验证 NaN 拦截：即使补齐计算产生了除 0 或无效指标，各维度也必须没有 NaN
        for (int i = 0; i < vector.length; i++) {
            assertFalse(Double.isNaN(vector[i]), "维度 " + i + " 包含 NaN!");
            assertFalse(Double.isInfinite(vector[i]), "维度 " + i + " 包含 Infinity!");
        }
    }

    @Test
    @DisplayName("vectorize — 模拟多维度异常市场数据（分母为 0 或 NaN），能够全部防御性拦截并替换为 0.0")
    void testVectorizeWithNaNAndInfinityProtection() {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime baseTime = LocalDateTime.now();
        // 构造 40 根全部价格为零、成交量与成交笔数为零的极端 K 线（会极大概率引发技术指标的除以零或无穷大）
        for (int i = 0; i < 40; i++) {
            klines.add(createKline("BTC_USDT", baseTime.minusMinutes(40 - i), 0.0, 0.0, 0.0, 0.0, 0.0, 0));
        }

        double[] vector = vectorizer.vectorize(klines);
        assertNotNull(vector);
        assertEquals(30, vector.length);

        // 验证所有防 NaN 和 Infinity 门禁
        for (int i = 0; i < vector.length; i++) {
            assertFalse(Double.isNaN(vector[i]), "异常数据下维度 " + i + " 包含 NaN!");
            assertFalse(Double.isInfinite(vector[i]), "异常数据下维度 " + i + " 包含 Infinity!");
            if (i == 16) {
                assertEquals(0.5, vector[i], 1e-6, "第 " + i + " 维 Bollinger %B 在极端数据下应默认为 0.5");
            } else if (i == 18 || i == 19 || i == 27) {
                assertEquals(-1.0, vector[i], 1e-6, "第 " + i + " 维相对偏离度在价格为 0 时应为 -1.0");
            } else if (i != 10 && i != 11 && i != 12 && i != 20 && i != 21 && i != 22) {
                // 排除 RSI / KDJ 这种带有内部固定默认返回（如 50.0 或 100.0）的库函数，其余计算项在全零输入下应全为 0.0
                assertEquals(0.0, vector[i], 1e-6, "第 " + i + " 维在极端数据下未能安全清零");
            }
        }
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
        assertEquals(expectedAvgTradeSize, vector[29], 1e-6);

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
