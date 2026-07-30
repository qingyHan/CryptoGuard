package com.crypto.cognition.caselib;

import com.crypto.common.analytics.TechnicalIndicators;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 市场技术特征向量化生成器 (FeatureVectorizer)。
 * <p>
 * 该类负责接收一段连续的历史 K 线数据序列，利用系统的标准技术指标算法 {@link TechnicalIndicators}，
 * 提取并提炼出一个极具代表性的高维 30 维手工量化特征向量 (Double 数组)。
 * 该特征向量用于描述当前时刻的市场微观状态，进而通过 pgvector 向量检索召回高度相似的历史案例。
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
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Component
public class FeatureVectorizer {

    private static final int REQUIRED_MIN_SIZE = 35; // 计算 MACD 至少需要 35 根 K 线

    /**
     * 将一段历史 K 线快照数据序列向量化为 30 维双精度特征数组。
     *
     * @param klines 历史 K 线序列（按时间戳升序排序，最新 K 线处于列表最末端）
     * @return 长度为 30 的特征向量双精度数组（如果 K 线序列不足，则会用默认安全的平滑值填充）
     */
    public double[] vectorize(List<KlineData> klines) {
        double[] vector = new double[30];
        if (klines == null || klines.isEmpty()) {
            log.warn("输入的 K 线序列为空，返回全零默认特征向量。");
            return vector;
        }

        // 补齐或截取 K 线数据以保证算法稳定性
        List<KlineData> cleanKlines = new ArrayList<>(klines);
        // 如果数据偏少，采用最前一根 K 线复制填充，保证特征计算不发生越界
        if (cleanKlines.size() < REQUIRED_MIN_SIZE) {
            KlineData first = cleanKlines.get(0);
            while (cleanKlines.size() < REQUIRED_MIN_SIZE) {
                cleanKlines.add(0, cloneKline(first));
            }
        }

        int latestIdx = cleanKlines.size() - 1;
        KlineData latest = cleanKlines.get(latestIdx);
        double latestClose = latest.getClose().doubleValue();
        double latestVolume = latest.getVolume().doubleValue();
        double latestTrades = latest.getTrades() == null ? 0.0 : latest.getTrades().doubleValue();

        // 1-5. 价格累计涨跌幅 (Return)
        vector[0] = getReturn(cleanKlines, latestIdx, 1);
        vector[1] = getReturn(cleanKlines, latestIdx, 3);
        vector[2] = getReturn(cleanKlines, latestIdx, 5);
        vector[3] = getReturn(cleanKlines, latestIdx, 10);
        vector[4] = getReturn(cleanKlines, latestIdx, 20);

        // 6-9. 成交量比率
        vector[5] = getVolumeRatio(cleanKlines, latestIdx, 5);
        vector[6] = getVolumeRatio(cleanKlines, latestIdx, 10);
        vector[7] = getVolumeRatio(cleanKlines, latestIdx, 20);
        vector[8] = getVolumeRatio(cleanKlines, latestIdx, 30);

        // 10. 成交笔数比率
        vector[9] = getTradesRatio(cleanKlines, latestIdx, 10);

        // 11-13. RSI 指标值
        vector[10] = TechnicalIndicators.calculateRSI(cleanKlines, 6);
        vector[11] = TechnicalIndicators.calculateRSI(cleanKlines, 12);
        vector[12] = TechnicalIndicators.calculateRSI(cleanKlines, 24);

        // 14-16. MACD
        TechnicalIndicators.MACDResult macd = TechnicalIndicators.calculateMACD(cleanKlines);
        vector[13] = macd.dif().doubleValue() / (latestClose > 0 ? latestClose : 1.0);
        vector[14] = macd.dea().doubleValue() / (latestClose > 0 ? latestClose : 1.0);
        vector[15] = macd.macd().doubleValue() / (latestClose > 0 ? latestClose : 1.0);

        // 17-20. Bollinger Bands
        TechnicalIndicators.EnhancedBollingerBandsResult bb = TechnicalIndicators.calculateEnhancedBollingerBands(cleanKlines, 20, 2.0);
        vector[16] = bb.getPercentB().doubleValue();
        vector[17] = bb.getBandwidth().doubleValue();
        vector[18] = (bb.getUpper().doubleValue() / (latestClose > 0 ? latestClose : 1.0)) - 1.0;
        vector[19] = (bb.getLower().doubleValue() / (latestClose > 0 ? latestClose : 1.0)) - 1.0;

        // 21-23. KDJ
        TechnicalIndicators.KDJResult kdj = TechnicalIndicators.calculateKDJ(cleanKlines, 9);
        vector[20] = kdj.k().doubleValue();
        vector[21] = kdj.d().doubleValue();
        vector[22] = kdj.j().doubleValue();

        // 24-25. 收益率波动率 (10/20 周期)
        vector[23] = calculateVolatility(cleanKlines, latestIdx, 10);
        vector[24] = calculateVolatility(cleanKlines, latestIdx, 20);

        // 26. ATR-14 比例
        double atr = TechnicalIndicators.calculateATR(cleanKlines, 14).doubleValue();
        vector[25] = atr / (latestClose > 0 ? latestClose : 1.0);

        // 27. K 线振幅百分比
        vector[26] = latest.calculateAmplitude().doubleValue();

        // 28. VWAP 相对偏离度
        double vwap = TechnicalIndicators.calculateVWAP(cleanKlines).doubleValue();
        vector[27] = (vwap / (latestClose > 0 ? latestClose : 1.0)) - 1.0;

        // 29. OBV 5周期累计变化率
        vector[28] = calculateOBVRate(cleanKlines, latestIdx, 5);

        // 30. 平均每笔交易成交量
        vector[29] = latestVolume / (latestTrades > 0 ? latestTrades : 1.0);

        // 防御性拦截 NaN 或 无穷大
        for (int i = 0; i < vector.length; i++) {
            if (Double.isNaN(vector[i]) || Double.isInfinite(vector[i])) {
                vector[i] = 0.0;
            }
        }

        return vector;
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

    private KlineData cloneKline(KlineData src) {
        return KlineData.builder()
                .symbol(src.getSymbol())
                .interval(src.getInterval())
                .openTime(src.getOpenTime())
                .closeTime(src.getCloseTime())
                .open(src.getOpen())
                .high(src.getHigh())
                .low(src.getLow())
                .close(src.getClose())
                .volume(src.getVolume())
                .quoteVolume(src.getQuoteVolume())
                .trades(src.getTrades())
                .insertTime(src.getInsertTime())
                .build();
    }
}
