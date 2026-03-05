package com.crypto.common.analytics;

import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 技术指标计算器 — 统一共享版本
 *
 * 业务无关的纯计算工具类，零外部依赖（仅依赖 KlineData POJO）。
 * 同时被 crypto-api-service 和 crypto-flink-jobs 引用，
 * 确保指标公式在所有模块中完全一致（Single Source of Truth）。
 *
 * 提供完整的技术分析指标计算:
 * 1. MACD (移动平均收敛/发散指标)
 * 2. 布林带 (Bollinger Bands)
 * 3. KDJ (随机指标)
 * 4. RSI (相对强弱指标)
 * 5. VWAP (成交量加权平均价)
 * 6. ATR (平均真实波幅)
 * 7. OBV (能量潮指标)
 * 8. SMA / EMA (移动平均)
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class TechnicalIndicators {

    private static final int SCALE = 8;
    private static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    // ========== 结果类（不可变记录，字段通过访问方法获取） ==========

    /** MACD 指标计算结果 */
    public record MACDResult(BigDecimal dif, BigDecimal dea, BigDecimal macd, String signal) {
    }

    /** KDJ 指标计算结果（使用 BigDecimal 避免浮点精度丢失） */
    public record KDJResult(BigDecimal k, BigDecimal d, BigDecimal j, String signal) {
    }

    /** 布林带计算结果 */
    public static class BollingerBandsResult {
        private final BigDecimal upper;
        private final BigDecimal middle;
        private final BigDecimal lower;
        private final BigDecimal bandwidth;
        private final String position;

        public BollingerBandsResult(BigDecimal upper, BigDecimal middle, BigDecimal lower,
                BigDecimal bandwidth, String position) {
            this.upper = upper;
            this.middle = middle;
            this.lower = lower;
            this.bandwidth = bandwidth;
            this.position = position;
        }

        public BigDecimal getUpper() { return upper; }
        public BigDecimal getMiddle() { return middle; }
        public BigDecimal getLower() { return lower; }
        public BigDecimal getBandwidth() { return bandwidth; }
        public String getPosition() { return position; }
    }

    /** 增强布林带结果 */
    public static class EnhancedBollingerBandsResult extends BollingerBandsResult {
        private final BigDecimal percentB;
        private final BigDecimal bandwidthValue;
        private final BigDecimal bandwidthPercent;
        private final String squeeze;

        public EnhancedBollingerBandsResult(BigDecimal upper, BigDecimal middle, BigDecimal lower,
                BigDecimal bandwidth, String position, BigDecimal percentB,
                BigDecimal bandwidthValue, BigDecimal bandwidthPercent,
                String squeeze) {
            super(upper, middle, lower, bandwidth, position);
            this.percentB = percentB;
            this.bandwidthValue = bandwidthValue;
            this.bandwidthPercent = bandwidthPercent;
            this.squeeze = squeeze;
        }

        public BigDecimal getPercentB() { return percentB; }
        public BigDecimal getBandwidthValue() { return bandwidthValue; }
        public BigDecimal getBandwidthPercent() { return bandwidthPercent; }
        public String getSqueeze() { return squeeze; }
    }

    // ========== MACD ==========

    /**
     * 计算 MACD 指标（Gerald Appel 标准定义）
     * DIF = EMA12 − EMA26, DEA = EMA(DIF, 9), MACD柱 = 2×(DIF−DEA)
     *
     * @param klines K线数据列表（至少34条）
     * @return MACD 计算结果
     */
    public static MACDResult calculateMACD(List<KlineData> klines) {
        if (klines == null || klines.size() < 34) {
            return new MACDResult(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "HOLD");
        }

        BigDecimal multiplier12 = BigDecimal.valueOf(2.0 / (12 + 1));
        BigDecimal multiplier26 = BigDecimal.valueOf(2.0 / (26 + 1));
        BigDecimal ema12 = klines.get(0).getClose();
        BigDecimal ema26 = klines.get(0).getClose();
        List<BigDecimal> difSeries = new ArrayList<>();

        for (int i = 1; i < klines.size(); i++) {
            BigDecimal price = klines.get(i).getClose();
            ema12 = price.multiply(multiplier12)
                    .add(ema12.multiply(BigDecimal.ONE.subtract(multiplier12)));
            ema26 = price.multiply(multiplier26)
                    .add(ema26.multiply(BigDecimal.ONE.subtract(multiplier26)));
            if (i >= 25) {
                difSeries.add(ema12.subtract(ema26));
            }
        }

        BigDecimal dif = ema12.subtract(ema26);
        BigDecimal dea = calculateEMA(difSeries, 9);
        BigDecimal macd = dif.subtract(dea).multiply(BigDecimal.valueOf(2));

        String signal = "HOLD";
        if (dif.compareTo(dea) > 0 && macd.compareTo(BigDecimal.ZERO) > 0) {
            signal = "BUY";
        } else if (dif.compareTo(dea) < 0 && macd.compareTo(BigDecimal.ZERO) < 0) {
            signal = "SELL";
        }

        return new MACDResult(dif, dea, macd, signal);
    }

    // ========== 布林带 ==========

    /**
     * 计算布林带
     *
     * @param klines       K线数据列表（至少 period 条）
     * @param period       周期（默认20）
     * @param stdDev       标准差倍数（默认2）
     * @param currentPrice 当前价格
     * @return 布林带计算结果
     */
    public static BollingerBandsResult calculateBollingerBands(List<KlineData> klines,
            int period, double stdDev, BigDecimal currentPrice) {
        if (klines == null || klines.size() < period) {
            return new BollingerBandsResult(BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, "IN");
        }

        List<KlineData> recentKlines = klines.subList(
                Math.max(0, klines.size() - period), klines.size());
        BigDecimal middle = calculateSMA(recentKlines, period);

        BigDecimal sumSquaredDiff = BigDecimal.ZERO;
        for (KlineData kline : recentKlines) {
            BigDecimal diff = kline.getClose().subtract(middle);
            sumSquaredDiff = sumSquaredDiff.add(diff.multiply(diff));
        }
        BigDecimal variance = sumSquaredDiff.divide(BigDecimal.valueOf(period), SCALE, ROUNDING);
        BigDecimal stdDevValue = BigDecimal.valueOf(Math.sqrt(variance.doubleValue()));

        BigDecimal multiplier = BigDecimal.valueOf(stdDev);
        BigDecimal upper = middle.add(stdDevValue.multiply(multiplier));
        BigDecimal lower = middle.subtract(stdDevValue.multiply(multiplier));

        BigDecimal bandwidth = upper.subtract(lower)
                .divide(middle, SCALE, ROUNDING)
                .multiply(BigDecimal.valueOf(100));

        String position = "IN";
        if (currentPrice.compareTo(upper) > 0) {
            position = "ABOVE";
        } else if (currentPrice.compareTo(lower) < 0) {
            position = "BELOW";
        }

        return new BollingerBandsResult(upper, middle, lower, bandwidth, position);
    }

    /**
     * 计算增强布林带（含 %B、带宽百分比、挤压检测）
     */
    public static EnhancedBollingerBandsResult calculateEnhancedBollingerBands(
            List<KlineData> klines, int period, double multiplier) {
        if (klines == null || klines.size() < period) {
            return new EnhancedBollingerBandsResult(
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, "IN", new BigDecimal("0.5"), BigDecimal.ZERO, BigDecimal.ZERO, "NORMAL");
        }

        BigDecimal middle = calculateSMA(klines, period);
        BigDecimal sumSquaredDiff = BigDecimal.ZERO;
        int count = Math.min(period, klines.size());

        for (int i = klines.size() - count; i < klines.size(); i++) {
            BigDecimal diff = klines.get(i).getClose().subtract(middle);
            sumSquaredDiff = sumSquaredDiff.add(diff.multiply(diff));
        }

        BigDecimal variance = sumSquaredDiff.divide(BigDecimal.valueOf(count), SCALE, ROUNDING);
        BigDecimal stdDev = BigDecimal.valueOf(Math.sqrt(variance.doubleValue()));

        BigDecimal multiplierBD = BigDecimal.valueOf(multiplier);
        BigDecimal upper = middle.add(stdDev.multiply(multiplierBD));
        BigDecimal lower = middle.subtract(stdDev.multiply(multiplierBD));

        BigDecimal currentPrice = klines.get(klines.size() - 1).getClose();
        BigDecimal bandWidth = upper.subtract(lower);
        BigDecimal percentB = new BigDecimal("0.5");
        if (bandWidth.compareTo(BigDecimal.ZERO) > 0) {
            percentB = currentPrice.subtract(lower)
                    .divide(bandWidth, SCALE, ROUNDING);
        }

        BigDecimal bandwidthPercent = BigDecimal.ZERO;
        if (middle.compareTo(BigDecimal.ZERO) > 0) {
            bandwidthPercent = bandWidth.divide(middle, SCALE, ROUNDING)
                    .multiply(BigDecimal.valueOf(100));
        }

        String position = currentPrice.compareTo(upper) > 0 ? "ABOVE"
                : currentPrice.compareTo(lower) < 0 ? "BELOW" : "IN";

        String squeeze = bandwidthPercent.doubleValue() < 2.0 ? "SQUEEZE"
                : bandwidthPercent.doubleValue() > 10.0 ? "EXPANSION" : "NORMAL";

        return new EnhancedBollingerBandsResult(
                upper, middle, lower, bandwidthPercent, position,
                percentB, bandWidth, bandwidthPercent, squeeze);
    }

    // ========== KDJ ==========

    /**
     * 计算 KDJ 指标（George Lane 随机振荡器，SMA3 递推平滑）
     *
     * @param klines K线数据列表（至少 period 条）
     * @param period RSV 周期（默认9）
     * @return KDJ 计算结果
     */
    public static KDJResult calculateKDJ(List<KlineData> klines, int period) {
        if (klines == null || klines.size() < period) {
            return new KDJResult(new BigDecimal("50"), new BigDecimal("50"), new BigDecimal("50"), "NEUTRAL");
        }

        BigDecimal TWO_THIRDS = BigDecimal.valueOf(2).divide(BigDecimal.valueOf(3), SCALE, ROUNDING);
        BigDecimal ONE_THIRD = BigDecimal.ONE.subtract(TWO_THIRDS);
        BigDecimal k = new BigDecimal("50");
        BigDecimal d = new BigDecimal("50");

        for (int i = period - 1; i < klines.size(); i++) {
            BigDecimal currentClose = klines.get(i).getClose();
            BigDecimal lowestLow = klines.get(i).getLow();
            BigDecimal highestHigh = klines.get(i).getHigh();

            for (int j = i - period + 1; j <= i; j++) {
                if (klines.get(j).getLow().compareTo(lowestLow) < 0) {
                    lowestLow = klines.get(j).getLow();
                }
                if (klines.get(j).getHigh().compareTo(highestHigh) > 0) {
                    highestHigh = klines.get(j).getHigh();
                }
            }

            BigDecimal rsv = new BigDecimal("50");
            BigDecimal range = highestHigh.subtract(lowestLow);
            if (range.compareTo(BigDecimal.ZERO) > 0) {
                rsv = currentClose.subtract(lowestLow)
                        .divide(range, SCALE, ROUNDING)
                        .multiply(BigDecimal.valueOf(100));
            }

            k = TWO_THIRDS.multiply(k).add(ONE_THIRD.multiply(rsv)).setScale(SCALE, ROUNDING);
            d = TWO_THIRDS.multiply(d).add(ONE_THIRD.multiply(k)).setScale(SCALE, ROUNDING);
        }

        BigDecimal j = k.multiply(BigDecimal.valueOf(3)).subtract(d.multiply(BigDecimal.valueOf(2))).setScale(SCALE, ROUNDING);

        String signal = "NEUTRAL";
        BigDecimal EIGHTY = new BigDecimal("80");
        BigDecimal TWENTY = new BigDecimal("20");
        if (k.compareTo(EIGHTY) > 0 && d.compareTo(EIGHTY) > 0) signal = "OVERBOUGHT";
        else if (k.compareTo(TWENTY) < 0 && d.compareTo(TWENTY) < 0) signal = "OVERSOLD";

        return new KDJResult(k, d, j, signal);
    }

    // ========== RSI ==========

    /**
     * 计算 RSI（相对强弱指标）—— Wilder's Smoothed RSI
     * <p>
     * 使用 Wilder's 指数平滑法（而非简单移动平均）计算，
     * 这是技术分析行业标准的 RSI 算法。
     * 初始 avgGain/avgLoss 用前 period 根 K 线的 SMA 计算，
     * 之后每根 K 线用 EMA 递推：avg = (prev * (period-1) + current) / period
     * </p>
     *
     * @param klines K线数据列表
     * @param period RSI 周期（通常14）
     * @return RSI 值（0-100）
     */
    public static double calculateRSI(List<KlineData> klines, int period) {
        if (klines == null || klines.size() < period + 1) {
            return 50.0;
        }

        BigDecimal periodBD = BigDecimal.valueOf(period);
        BigDecimal periodMinus1 = BigDecimal.valueOf(period - 1);

        // Step 1: 计算初始 SMA（前 period 根 K 线）
        BigDecimal gainSum = BigDecimal.ZERO;
        BigDecimal lossSum = BigDecimal.ZERO;
        int startIdx = 1; // 从第二根开始，因为需要与前一根比较
        for (int i = startIdx; i <= period; i++) {
            BigDecimal change = klines.get(i).getClose()
                    .subtract(klines.get(i - 1).getClose());
            if (change.compareTo(BigDecimal.ZERO) > 0) {
                gainSum = gainSum.add(change);
            } else {
                lossSum = lossSum.add(change.abs());
            }
        }

        BigDecimal avgGain = gainSum.divide(periodBD, SCALE, ROUNDING);
        BigDecimal avgLoss = lossSum.divide(periodBD, SCALE, ROUNDING);

        // Step 2: Wilder's 指数平滑递推
        for (int i = period + 1; i < klines.size(); i++) {
            BigDecimal change = klines.get(i).getClose()
                    .subtract(klines.get(i - 1).getClose());
            BigDecimal currentGain = change.compareTo(BigDecimal.ZERO) > 0 ? change : BigDecimal.ZERO;
            BigDecimal currentLoss = change.compareTo(BigDecimal.ZERO) < 0 ? change.abs() : BigDecimal.ZERO;

            // Wilder's smoothing: avg = (prev * (period-1) + current) / period
            avgGain = avgGain.multiply(periodMinus1).add(currentGain).divide(periodBD, SCALE, ROUNDING);
            avgLoss = avgLoss.multiply(periodMinus1).add(currentLoss).divide(periodBD, SCALE, ROUNDING);
        }

        if (avgLoss.compareTo(BigDecimal.ZERO) == 0) return 100.0;

        BigDecimal rs = avgGain.divide(avgLoss, SCALE, ROUNDING);

        return BigDecimal.valueOf(100)
                .subtract(BigDecimal.valueOf(100)
                        .divide(BigDecimal.ONE.add(rs), SCALE, ROUNDING))
                .doubleValue();
    }

    // ========== VWAP ==========

    /**
     * 计算 VWAP（成交量加权平均价）
     */
    public static BigDecimal calculateVWAP(List<KlineData> klines) {
        if (klines == null || klines.isEmpty()) return BigDecimal.ZERO;

        BigDecimal sumPriceVolume = BigDecimal.ZERO;
        BigDecimal sumVolume = BigDecimal.ZERO;

        for (KlineData kline : klines) {
            BigDecimal typicalPrice = kline.getHigh()
                    .add(kline.getLow()).add(kline.getClose())
                    .divide(BigDecimal.valueOf(3), SCALE, ROUNDING);
            BigDecimal volume = kline.getVolume();
            sumPriceVolume = sumPriceVolume.add(typicalPrice.multiply(volume));
            sumVolume = sumVolume.add(volume);
        }

        if (sumVolume.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO;
        return sumPriceVolume.divide(sumVolume, SCALE, ROUNDING);
    }

    // ========== ATR ==========

    /**
     * 计算 ATR（平均真实波幅）
     */
    public static BigDecimal calculateATR(List<KlineData> klines, int period) {
        if (klines == null || klines.size() < period + 1) return BigDecimal.ZERO;

        List<BigDecimal> trueRanges = new ArrayList<>();
        for (int i = 1; i < klines.size(); i++) {
            KlineData current = klines.get(i);
            KlineData previous = klines.get(i - 1);
            BigDecimal highLow = current.getHigh().subtract(current.getLow());
            BigDecimal highPrevClose = current.getHigh().subtract(previous.getClose()).abs();
            BigDecimal lowPrevClose = current.getLow().subtract(previous.getClose()).abs();
            trueRanges.add(highLow.max(highPrevClose).max(lowPrevClose));
        }

        BigDecimal sum = BigDecimal.ZERO;
        int count = Math.min(period, trueRanges.size());
        for (int i = trueRanges.size() - count; i < trueRanges.size(); i++) {
            sum = sum.add(trueRanges.get(i));
        }
        return sum.divide(BigDecimal.valueOf(count), SCALE, ROUNDING);
    }

    // ========== OBV ==========

    /**
     * 计算 OBV（能量潮指标）
     */
    public static BigDecimal calculateOBV(List<KlineData> klines) {
        if (klines == null || klines.size() < 2) return BigDecimal.ZERO;

        BigDecimal obv = BigDecimal.ZERO;
        for (int i = 1; i < klines.size(); i++) {
            int cmp = klines.get(i).getClose().compareTo(klines.get(i - 1).getClose());
            if (cmp > 0) obv = obv.add(klines.get(i).getVolume());
            else if (cmp < 0) obv = obv.subtract(klines.get(i).getVolume());
        }
        return obv;
    }

    // ========== 移动平均 ==========

    /**
     * 计算简单移动平均（SMA）— 取列表末尾 period 条数据
     */
    public static BigDecimal calculateSMA(List<KlineData> klines, int period) {
        if (klines == null || klines.isEmpty()) return BigDecimal.ZERO;

        BigDecimal sum = BigDecimal.ZERO;
        int count = Math.min(period, klines.size());
        for (int i = klines.size() - count; i < klines.size(); i++) {
            sum = sum.add(klines.get(i).getClose());
        }
        return sum.divide(BigDecimal.valueOf(count), SCALE, ROUNDING);
    }

    /**
     * 计算 EMA（指数移动平均）— 基于 KlineData 收盘价
     */
    public static BigDecimal calculateEMAValue(List<KlineData> klines, int period) {
        if (klines == null || klines.isEmpty()) return BigDecimal.ZERO;

        List<BigDecimal> closePrices = new ArrayList<>();
        for (KlineData kline : klines) {
            closePrices.add(kline.getClose());
        }
        return calculateEMA(closePrices, period);
    }

    /**
     * 计算 EMA — 基于 BigDecimal 值序列（用于 MACD DIF 序列等）
     */
    public static BigDecimal calculateEMA(List<BigDecimal> prices, int period) {
        if (prices == null || prices.isEmpty()) return BigDecimal.ZERO;

        BigDecimal multiplier = BigDecimal.valueOf(2.0 / (period + 1));
        BigDecimal ema = prices.get(0);

        for (int i = 1; i < prices.size(); i++) {
            ema = prices.get(i).multiply(multiplier)
                    .add(ema.multiply(BigDecimal.ONE.subtract(multiplier)));
        }
        return ema.setScale(SCALE, ROUNDING);
    }

    // ========== MACD 趋势 ==========

    /**
     * 计算 MACD 柱状图变化趋势
     *
     * @return INCREASING / DECREASING / FLAT
     */
    public static String calculateMACDTrend(List<KlineData> klines) {
        if (klines == null || klines.size() < 35) return "FLAT";

        MACDResult current = calculateMACD(klines);
        MACDResult previous = calculateMACD(klines.subList(0, klines.size() - 1));

        int cmp = current.macd().compareTo(previous.macd());
        return cmp > 0 ? "INCREASING" : cmp < 0 ? "DECREASING" : "FLAT";
    }
}
