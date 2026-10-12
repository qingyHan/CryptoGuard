package com.crypto.cognition.caselib;

import com.crypto.common.analytics.TechnicalIndicators;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 市场技术特征向量化生成器 (FeatureVectorizer)。
 * <p>
 * 该类负责接收一段连续的历史 K 线数据序列，利用系统的标准技术指标算法 {@link TechnicalIndicators}，
 * 提取并提炼出一个稳定的 30 维量化特征向量 (Double 数组)。
 * 该向量使用固定表征摘要写入案例库，再由 L2 距离召回相似的历史案例。
 * </p>
 * 
 * <h3>30 维手工量化特征定义：</h3>
 * <ol>
 *   <li>1 周期价格涨跌幅 (Return 1m)</li>
 *   <li>3 周期价格累计涨跌幅 (Return 3m)</li>
 *   <li>5 周期价格累计涨跌幅 (Return 5m)</li>
 *   <li>10 周期价格累计涨跌幅 (Return 10m)</li>
 *   <li>20 周期价格累计涨跌幅 (Return 20m)</li>
 *   <li>当前成交量 / 过去 5 周期平均成交量比率</li>
 *   <li>当前成交量 / 过去 10 周期平均成交量比率</li>
 *   <li>当前成交量 / 过去 20 周期平均成交量比率</li>
 *   <li>当前成交量 / 过去 30 周期平均成交量比率</li>
 *   <li>当前成交笔数 / 过去 10 周期平均成交笔数比率</li>
 *   <li>RSI-6 指标值</li>
 *   <li>RSI-12 指标值</li>
 *   <li>RSI-24 指标值</li>
 *   <li>MACD DIF / 当前价格</li>
 *   <li>MACD DEA / 当前价格</li>
 *   <li>MACD 柱状值 / 当前价格</li>
 *   <li>布林带 %B (当前价格所处带宽相对位置)</li>
 *   <li>布林带带宽 (Bandwidth)</li>
 *   <li>布林带上轨 / 当前价格 - 1.0</li>
 *   <li>布林带下轨 / 当前价格 - 1.0</li>
 *   <li>KDJ K 指标值</li>
 *   <li>KDJ D 指标值</li>
 *   <li>KDJ J 指标值</li>
 *   <li>过去 10 周期价格收益率的波动率 (Standard Deviation of Returns)</li>
 *   <li>过去 20 周期价格收益率的波动率 (Standard Deviation of Returns)</li>
 *   <li>ATR-14 / 当前价格 (平均真实波幅比例)</li>
 *   <li>当前 K 线振幅百分比 (Amplitude)</li>
 *   <li>VWAP / 当前价格 - 1.0</li>
 *   <li>过去 5 周期能量潮 (OBV) 的累计变化率</li>
 *   <li>当前平均每笔交易的成交量 (Average Trade Size: Volume / Trades)</li>
 * </ol>
 */
@Slf4j
@Component
public class FeatureVectorizer {

    private static final int REQUIRED_MIN_SIZE = 35; // 计算 MACD 至少需要 35 根已闭合 K 线

    /**
     * 将一段历史 K 线快照数据序列向量化为 30 维双精度特征数组。
     *
     * @param klines 历史 K 线序列（按时间戳升序排序，最新 K 线处于列表最末端）
 * @return 长度为 30 的特征向量双精度数组
     * @throws IllegalArgumentException 当窗口不足、未按时间升序或包含无效价格时抛出；
     *                                  不能用复制 K 线或零向量伪造案例
     */
    public double[] vectorize(List<KlineData> klines) {
        if (klines == null || klines.size() < REQUIRED_MIN_SIZE) {
            throw new IllegalArgumentException("insufficient_closed_1m_bars");
        }
        for (int i = 0; i < klines.size(); i++) {
            KlineData kline = klines.get(i);
            if (kline == null || !"1m".equalsIgnoreCase(kline.getInterval())
                    || kline.getOpenTime() == null || kline.getCloseTime() == null
                    || kline.getClose() == null || kline.getHigh() == null || kline.getLow() == null
                    || kline.getVolume() == null
                    || !Double.isFinite(kline.getClose().doubleValue())
                    || !Double.isFinite(kline.getHigh().doubleValue())
                    || !Double.isFinite(kline.getLow().doubleValue())
                    || !Double.isFinite(kline.getVolume().doubleValue())
                    || kline.getClose().signum() <= 0
                    || kline.getHigh().signum() <= 0
                    || kline.getLow().signum() <= 0
                    || kline.getVolume().signum() < 0) {
                throw new IllegalArgumentException("invalid_closed_1m_bar");
            }
            if (i > 0) {
                KlineData previous = klines.get(i - 1);
                if (!kline.getOpenTime().isAfter(previous.getOpenTime())
                        || !kline.getOpenTime().equals(previous.getOpenTime().plusMinutes(1))
                        || previous.getCloseTime().isAfter(kline.getOpenTime())) {
                    throw new IllegalArgumentException("non_contiguous_1m_bars");
                }
            }
        }

        double[] vector = new double[30];
        int latestIdx = klines.size() - 1;
        KlineData latest = klines.get(latestIdx);
        double latestClose = latest.getClose().doubleValue();
        double latestVolume = latest.getVolume().doubleValue();
        double latestTrades = latest.getTrades() == null ? 0.0 : latest.getTrades().doubleValue();

        // 1-5. 价格累计涨跌幅 (Return)
        vector[0] = getReturn(klines, latestIdx, 1);
        vector[1] = getReturn(klines, latestIdx, 3);
        vector[2] = getReturn(klines, latestIdx, 5);
        vector[3] = getReturn(klines, latestIdx, 10);
        vector[4] = getReturn(klines, latestIdx, 20);

        // 6-9. 成交量比率
        vector[5] = getVolumeRatio(klines, latestIdx, 5);
        vector[6] = getVolumeRatio(klines, latestIdx, 10);
        vector[7] = getVolumeRatio(klines, latestIdx, 20);
        vector[8] = getVolumeRatio(klines, latestIdx, 30);

        // 10. 成交笔数比率
        vector[9] = getTradesRatio(klines, latestIdx, 10);

        // 11-13. RSI 指标值
        vector[10] = TechnicalIndicators.calculateRSI(klines, 6);
        vector[11] = TechnicalIndicators.calculateRSI(klines, 12);
        vector[12] = TechnicalIndicators.calculateRSI(klines, 24);

        // 14-16. MACD
        TechnicalIndicators.MACDResult macd = TechnicalIndicators.calculateMACD(klines);
        vector[13] = macd.dif().doubleValue() / (latestClose > 0 ? latestClose : 1.0);
        vector[14] = macd.dea().doubleValue() / (latestClose > 0 ? latestClose : 1.0);
        vector[15] = macd.macd().doubleValue() / (latestClose > 0 ? latestClose : 1.0);

        // 17-20. Bollinger Bands
        TechnicalIndicators.EnhancedBollingerBandsResult bb = TechnicalIndicators.calculateEnhancedBollingerBands(klines, 20, 2.0);
        vector[16] = bb.getPercentB().doubleValue();
        vector[17] = bb.getBandwidth().doubleValue();
        vector[18] = (bb.getUpper().doubleValue() / (latestClose > 0 ? latestClose : 1.0)) - 1.0;
        vector[19] = (bb.getLower().doubleValue() / (latestClose > 0 ? latestClose : 1.0)) - 1.0;

        // 21-23. KDJ
        TechnicalIndicators.KDJResult kdj = TechnicalIndicators.calculateKDJ(klines, 9);
        vector[20] = kdj.k().doubleValue();
        vector[21] = kdj.d().doubleValue();
        vector[22] = kdj.j().doubleValue();

        // 24-25. 收益率波动率 (10/20 周期)
        vector[23] = calculateVolatility(klines, latestIdx, 10);
        vector[24] = calculateVolatility(klines, latestIdx, 20);

        // 26. ATR-14 比例
        double atr = TechnicalIndicators.calculateATR(klines, 14).doubleValue();
        vector[25] = atr / (latestClose > 0 ? latestClose : 1.0);

        // 27. K 线振幅百分比
        vector[26] = latest.calculateAmplitude().doubleValue();

        // 28. VWAP 相对偏离度
        double vwap = TechnicalIndicators.calculateVWAP(klines).doubleValue();
        vector[27] = (vwap / (latestClose > 0 ? latestClose : 1.0)) - 1.0;

        // 29. OBV 5周期累计变化率
        vector[28] = calculateOBVRate(klines, latestIdx, 5);

        // 30. 平均每笔交易成交量
        vector[29] = latestVolume / (latestTrades > 0 ? latestTrades : 1.0);

        // pgvector 使用 L2 距离。所有维度必须具有可比尺度，否则 RSI、价格量级或
        // 平均成交量会单独支配相似度，导致跨交易对召回失真。归一化规则是表征契约的一部分，
        // 修改时必须同步更新 PgvectorClient 的 representation digest 并重新生成历史向量。
        normalizeVector(vector, latestClose);
        for (double value : vector) {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("non_finite_feature");
            }
        }

        return vector;
    }

    private void normalizeVector(double[] vector, double latestClose) {
        for (int i = 0; i < vector.length; i++) {
            double value = vector[i];
            vector[i] = switch (i) {
                // 收益率、波动率、ATR、振幅和相对偏离量。
                case 0, 1, 2, 3, 4, 13, 14, 15, 17, 18, 19, 23, 24, 25, 26, 27, 28 ->
                        Math.tanh(value / 0.20);
                // 比率使用对数缩放，使 0.1 倍和 10 倍具有对称影响。
                case 5, 6, 7, 8, 9 -> Math.tanh(Math.log(Math.max(value, 1e-12)));
                // 摆动指标映射到固定的 [-1, 1] 区间。
                case 10, 11, 12, 20, 21, 22 -> clamp(value / 50.0 - 1.0);
                // 布林 %B 已经位于 [0, 1] 区间。
                case 16 -> clamp(value * 2.0 - 1.0);
                // 平均每笔成交量相对当前价格归一化为无量纲值。
                case 29 -> Math.tanh(value / Math.max(latestClose, 1e-12));
                default -> throw new IllegalStateException("unsupported feature index: " + i);
            };
        }
    }

    private double clamp(double value) {
        return Math.max(-1.0, Math.min(1.0, value));
    }

    private double getReturn(List<KlineData> klines, int latestIdx, int period) {
        int targetIdx = latestIdx - period;
        if (targetIdx < 0) return 0.0;
        double prevClose = klines.get(targetIdx).getClose().doubleValue();
        double currClose = klines.get(latestIdx).getClose().doubleValue();
        if (prevClose <= 0.0) return 0.0;
        return (currClose - prevClose) / prevClose;
    }

    private double getVolumeRatio(List<KlineData> klines, int latestIdx, int period) {
        double currentVol = klines.get(latestIdx).getVolume().doubleValue();
        double sum = 0.0;
        int count = 0;
        for (int i = Math.max(0, latestIdx - period); i < latestIdx; i++) {
            sum += klines.get(i).getVolume().doubleValue();
            count++;
        }
        double avg = count > 0 ? sum / count : 1.0;
        return currentVol / (avg > 0 ? avg : 1.0);
    }

    private double getTradesRatio(List<KlineData> klines, int latestIdx, int period) {
        Number currentTradeCount = klines.get(latestIdx).getTrades();
        double currentTrades = currentTradeCount == null ? 0.0 : currentTradeCount.doubleValue();
        double sum = 0.0;
        int count = 0;
        for (int i = Math.max(0, latestIdx - period); i < latestIdx; i++) {
            Number tradeCount = klines.get(i).getTrades();
            sum += tradeCount == null ? 0.0 : tradeCount.doubleValue();
            count++;
        }
        double avg = count > 0 ? sum / count : 1.0;
        return currentTrades / (avg > 0 ? avg : 1.0);
    }

    private double calculateVolatility(List<KlineData> klines, int latestIdx, int period) {
        int startIdx = latestIdx - period;
        if (startIdx < 0) startIdx = 0;
        int n = latestIdx - startIdx;
        if (n <= 1) return 0.0;

        double[] returns = new double[n];
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            double c0 = klines.get(startIdx + i).getClose().doubleValue();
            double c1 = klines.get(startIdx + i + 1).getClose().doubleValue();
            returns[i] = c0 > 0 ? (c1 - c0) / c0 : 0.0;
            sum += returns[i];
        }

        double mean = sum / n;
        double sumSquaredDiff = 0.0;
        for (int i = 0; i < n; i++) {
            double diff = returns[i] - mean;
            sumSquaredDiff += diff * diff;
        }

        return Math.sqrt(sumSquaredDiff / (n - 1));
    }

    private double calculateOBVRate(List<KlineData> klines, int latestIdx, int period) {
        int targetIdx = latestIdx - period;
        if (targetIdx < 0) return 0.0;
        List<KlineData> subKlinesCurrent = klines.subList(0, latestIdx + 1);
        List<KlineData> subKlinesPrev = klines.subList(0, targetIdx + 1);

        double obvCurrent = TechnicalIndicators.calculateOBV(subKlinesCurrent).doubleValue();
        double obvPrev = TechnicalIndicators.calculateOBV(subKlinesPrev).doubleValue();

        if (obvPrev == 0.0) {
            return obvCurrent > 0 ? 1.0 : obvCurrent < 0 ? -1.0 : 0.0;
        }
        return (obvCurrent - obvPrev) / Math.abs(obvPrev);
    }

}
