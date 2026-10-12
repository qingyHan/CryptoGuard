package com.crypto.flink.analytics;

import com.crypto.common.analytics.TechnicalIndicators;
import com.crypto.common.entity.KlineData;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 实时数据分析器 - 挖掘数据价值
 * 
 * 核心功能：
 * 1. 趋势分析：识别上涨/下跌/震荡趋势
 * 2. 异常检测：价格突变、交易量异常
 * 3. 波动率计算：评估市场风险
 * 4. 支撑位/压力位识别
 * 5. 动量指标计算
 */
@Slf4j
@Data
public class RealTimeAnalyzer implements Serializable {

    private static final long serialVersionUID = 1L;
    private static final int TREND_WINDOW = 20; // 趋势分析窗口：20条K线
    private static final int VOLATILITY_WINDOW = 30; // 波动率计算窗口：30条K线
    private static final BigDecimal SPIKE_THRESHOLD = new BigDecimal("0.03"); // 3% 价格突变阈值

    private final String symbol;
    private final ArrayList<KlineData> dataWindow;

    public RealTimeAnalyzer(String symbol) {
        this.symbol = symbol;
        this.dataWindow = new ArrayList<>();
    }

    /**
     * 添加新数据并触发分析
     */
    public AnalysisResult analyze(KlineData newData) {
        if (newData == null || newData.getOpenTime() == null) {
            return AnalysisResult.insufficient(symbol);
        }
        boolean correction = false;
        for (int i = 0; i < dataWindow.size(); i++) {
            KlineData existing = dataWindow.get(i);
            if (existing.getOpenTime() != null && existing.getOpenTime().equals(newData.getOpenTime())) {
                dataWindow.set(i, newData);
                correction = true;
                break;
            }
        }
        if (!correction) {
            dataWindow.add(newData);
            dataWindow.sort(java.util.Comparator.comparing(KlineData::getOpenTime));
        }

        // 保持窗口大小
        while (dataWindow.size() > Math.max(TREND_WINDOW, VOLATILITY_WINDOW)) {
            dataWindow.remove(0);
        }

        if (dataWindow.size() < 10) {
            return AnalysisResult.insufficient(symbol);
        }

        AnalysisResult result = new AnalysisResult();
        result.setSymbol(symbol);
        KlineData latest = dataWindow.get(dataWindow.size() - 1);
        result.setCurrentPrice(latest.getClose());
        result.setTimestamp(
                latest.getCloseTime() != null ? latest.getCloseTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                        : null);

        // 1. 趋势分析
        result.setTrend(analyzeTrend());
        result.setTrendStrength(calculateTrendStrength());

        // 2. 异常检测
        result.setPriceSpike(detectPriceSpike(latest));
        result.setVolumeAnomaly(detectVolumeAnomaly(latest));

        // 3. 波动率计算
        result.setVolatility(calculateVolatility());
        result.setRiskLevel(assessRiskLevel(result.getVolatility()));

        // 4. 支撑位/压力位
        result.setSupportLevel(findSupportLevel());
        result.setResistanceLevel(findResistanceLevel());

        // 5. 动量指标
        result.setMomentum(calculateMomentum());
        result.setRsi(calculateRSI());

        return result;
    }

    /**
     * 趋势分析：基于移动平均线
     */
    private TrendDirection analyzeTrend() {
        if (dataWindow.size() < TREND_WINDOW) {
            return TrendDirection.UNKNOWN;
        }

        List<KlineData> trendData = dataWindow.subList(
                Math.max(0, dataWindow.size() - TREND_WINDOW), dataWindow.size());

        BigDecimal ma5 = calculateMA(trendData, 5);
        BigDecimal ma10 = calculateMA(trendData, 10);
        BigDecimal ma20 = calculateMA(trendData, 20);

        // 多头排列：MA5 > MA10 > MA20
        if (ma5.compareTo(ma10) > 0 && ma10.compareTo(ma20) > 0) {
            return TrendDirection.UPTREND;
        }
        // 空头排列：MA5 < MA10 < MA20
        else if (ma5.compareTo(ma10) < 0 && ma10.compareTo(ma20) < 0) {
            return TrendDirection.DOWNTREND;
        }
        // 震荡
        else {
            return TrendDirection.SIDEWAYS;
        }
    }

    /**
     * 计算移动平均线
     */
    private BigDecimal calculateMA(List<KlineData> data, int period) {
        if (data.size() < period) {
            period = data.size();
        }

        BigDecimal sum = BigDecimal.ZERO;
        List<KlineData> subset = data.subList(data.size() - period, data.size());

        for (KlineData kline : subset) {
            sum = sum.add(kline.getClose());
        }

        return sum.divide(BigDecimal.valueOf(period), 8, RoundingMode.HALF_UP);
    }

    /**
     * 计算趋势强度（0-100）
     */
    private double calculateTrendStrength() {
        if (dataWindow.size() < 10) {
            return 0;
        }

        int consecutiveCount = 0;
        boolean isRising = dataWindow.get(dataWindow.size() - 1).getClose()
                .compareTo(dataWindow.get(dataWindow.size() - 2).getClose()) > 0;

        for (int i = dataWindow.size() - 1; i > 0; i--) {
            boolean currentRising = dataWindow.get(i).getClose()
                    .compareTo(dataWindow.get(i - 1).getClose()) > 0;

            if (currentRising == isRising) {
                consecutiveCount++;
            } else {
                break;
            }
        }

        return Math.min(100, consecutiveCount * 10.0);
    }

    /**
     * 检测价格突变
     */
    private boolean detectPriceSpike(KlineData current) {
        if (dataWindow.size() < 2) {
            return false;
        }

        KlineData previous = dataWindow.get(dataWindow.size() - 2);
        BigDecimal change = current.getClose().subtract(previous.getClose())
                .divide(previous.getClose(), 8, RoundingMode.HALF_UP)
                .abs();

        return change.compareTo(SPIKE_THRESHOLD) > 0;
    }

    /**
     * 检测交易量异常
     */
    private boolean detectVolumeAnomaly(KlineData current) {
        if (dataWindow.size() < 10) {
            return false;
        }

        // 计算平均交易量
        BigDecimal avgVolume = BigDecimal.ZERO;
        for (int i = 0; i < dataWindow.size() - 1; i++) {
            avgVolume = avgVolume.add(dataWindow.get(i).getVolume());
        }
        avgVolume = avgVolume.divide(BigDecimal.valueOf(dataWindow.size() - 1), 8, RoundingMode.HALF_UP);

        // 当前交易量超过平均值的3倍
        return current.getVolume().compareTo(avgVolume.multiply(BigDecimal.valueOf(3))) > 0;
    }

    /**
     * 计算波动率（对数收益率标准差）
     * σ = sqrt(1/n × Σ(ln(P_t/P_{t-1}))^2)
     */
    private double calculateVolatility() {
        if (dataWindow.size() < VOLATILITY_WINDOW) {
            return 0;
        }

        List<KlineData> volData = dataWindow.subList(
                dataWindow.size() - VOLATILITY_WINDOW, dataWindow.size());

        // 计算对数收益率序列
        List<Double> logReturns = new ArrayList<>();
        for (int i = 1; i < volData.size(); i++) {
            double prev = volData.get(i - 1).getClose().doubleValue();
            double curr = volData.get(i).getClose().doubleValue();
            if (prev > 0) {
                logReturns.add(Math.log(curr / prev));
            }
        }

        if (logReturns.isEmpty()) {
            return 0;
        }

        // 计算对数收益率的均值
        double mean = logReturns.stream().mapToDouble(Double::doubleValue).average().orElse(0);

        // 计算方差
        double variance = logReturns.stream()
                .mapToDouble(r -> (r - mean) * (r - mean))
                .sum() / logReturns.size();

        return Math.sqrt(variance);
    }

    /**
     * 评估风险等级（基于对数收益率波动率）
     * 加密货币1分钟K线典型波动率范围: 0.001~0.05+
     */
    private RiskLevel assessRiskLevel(double volatility) {
        if (volatility < 0.005) {
            return RiskLevel.LOW;        // <0.5% 低波动
        } else if (volatility < 0.015) {
            return RiskLevel.MEDIUM;     // 0.5%-1.5% 中等波动
        } else if (volatility < 0.03) {
            return RiskLevel.HIGH;       // 1.5%-3% 高波动
        } else {
            return RiskLevel.EXTREME;    // >3% 极端波动
        }
    }

    /**
     * 查找支撑位（最近的最低价）
     */
    private BigDecimal findSupportLevel() {
        if (dataWindow.isEmpty()) {
            return BigDecimal.ZERO;
        }

        BigDecimal support = dataWindow.get(0).getLow();
        for (KlineData kline : dataWindow) {
            if (kline.getLow().compareTo(support) < 0) {
                support = kline.getLow();
            }
        }
        return support;
    }

    /**
     * 查找压力位（最近的最高价）
     */
    private BigDecimal findResistanceLevel() {
        if (dataWindow.isEmpty()) {
            return BigDecimal.ZERO;
        }

        BigDecimal resistance = dataWindow.get(0).getHigh();
        for (KlineData kline : dataWindow) {
            if (kline.getHigh().compareTo(resistance) > 0) {
                resistance = kline.getHigh();
            }
        }
        return resistance;
    }

    /**
     * 计算动量（价格变化速度）
     */
    private double calculateMomentum() {
        if (dataWindow.size() < 10) {
            return 0;
        }

        BigDecimal current = dataWindow.getLast().getClose();
        BigDecimal previous = dataWindow.get(dataWindow.size() - 10).getClose();

        return current.subtract(previous)
                .divide(previous, 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .doubleValue();
    }

    /**
     * 计算MACD指标
     */
    public TechnicalIndicators.MACDResult calculateMACDIndicator() {
        if (dataWindow.size() < 34) {
            return new TechnicalIndicators.MACDResult(
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "HOLD");
        }
        return TechnicalIndicators.calculateMACD(new ArrayList<>(dataWindow));
    }

    /**
     * 计算布林带
     */
    public TechnicalIndicators.BollingerBandsResult calculateBollingerBands() {
        if (dataWindow.isEmpty()) {
            return new TechnicalIndicators.BollingerBandsResult(
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "IN");
        }
        BigDecimal currentPrice = dataWindow.getLast().getClose();
        return TechnicalIndicators.calculateBollingerBands(
                new ArrayList<>(dataWindow), 20, 2.0, currentPrice);
    }

    /**
     * 计算KDJ指标
     */
    public TechnicalIndicators.KDJResult calculateKDJIndicator() {
        if (dataWindow.size() < 9) {
            return new TechnicalIndicators.KDJResult(new BigDecimal("50"), new BigDecimal("50"), new BigDecimal("50"), "NEUTRAL");
        }
        return TechnicalIndicators.calculateKDJ(new ArrayList<>(dataWindow), 9);
    }

    /**
     * 计算VWAP
     */
    public BigDecimal calculateVWAP() {
        return TechnicalIndicators.calculateVWAP(new ArrayList<>(dataWindow));
    }

    /**
     * 计算ATR
     */
    public BigDecimal calculateATR() {
        if (dataWindow.size() < 15) {
            return BigDecimal.ZERO;
        }
        return TechnicalIndicators.calculateATR(new ArrayList<>(dataWindow), 14);
    }

    /**
     * 计算RSI（相对强弱指标）—— 委托给 TechnicalIndicators 使用 Wilder's 平滑法
     */
    private double calculateRSI() {
        int period = 14;
        if (dataWindow.size() < period + 1) {
            return 50; // 中性值
        }
        return TechnicalIndicators.calculateRSI(new ArrayList<>(dataWindow), period);
    }

    /**
     * 趋势方向
     */
    public enum TrendDirection {
        UPTREND("上涨"),
        DOWNTREND("下跌"),
        SIDEWAYS("震荡"),
        UNKNOWN("未知");

        private final String description;

        TrendDirection(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    /**
     * 风险等级
     */
    public enum RiskLevel {
        LOW("低风险"),
        MEDIUM("中等风险"),
        HIGH("高风险"),
        EXTREME("极高风险");

        private final String description;

        RiskLevel(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    /**
     * 分析结果
     */
    @Data
    public static class AnalysisResult {
        private String symbol;
        private BigDecimal currentPrice;
        private String timestamp;

        // 趋势分析
        private TrendDirection trend;
        private double trendStrength; // 0-100

        // 异常检测
        private boolean priceSpike;
        private boolean volumeAnomaly;

        // 风险评估
        private double volatility;
        private RiskLevel riskLevel;

        // 技术指标
        private BigDecimal supportLevel;
        private BigDecimal resistanceLevel;
        private double momentum;
        /** RSI；样本不足时为 null，而不是把“未知”编码成可触发阈值的 0。 */
        private Double rsi; // 0-100

        public static AnalysisResult insufficient(String symbol) {
            AnalysisResult result = new AnalysisResult();
            result.setSymbol(symbol);
            result.setTrend(TrendDirection.UNKNOWN);
            result.setRiskLevel(RiskLevel.LOW);
            result.setSupportLevel(BigDecimal.ZERO);
            result.setResistanceLevel(BigDecimal.ZERO);
            result.setCurrentPrice(BigDecimal.ZERO);
            result.setRsi(null);
            return result;
        }

        /**
         * 生成分析报告
         */
        public String generateReport() {
            StringBuilder report = new StringBuilder();
            report.append(String.format("【%s 实时分析报告】\n", symbol));
            report.append(String.format("当前价格: %s\n", currentPrice));
            report.append(String.format("趋势: %s (强度: %.1f%%)\n", trend.getDescription(), trendStrength));
            report.append(rsi == null
                    ? "RSI: unavailable (insufficient samples)\n"
                    : String.format("RSI: %.2f %s\n", rsi, getRSISignal()));
            report.append(String.format("波动率: %.2f (%s)\n", volatility, riskLevel.getDescription()));
            report.append(String.format("支撑位: %s | 压力位: %s\n", supportLevel, resistanceLevel));

            if (priceSpike) {
                report.append("⚠️ 检测到价格突变！\n");
            }
            if (volumeAnomaly) {
                report.append("⚠️ 检测到交易量异常！\n");
            }

            return report.toString();
        }

        private String getRSISignal() {
            if (rsi == null)
                return "(数据不足)";
            if (rsi > 70)
                return "(超买)";
            if (rsi < 30)
                return "(超卖)";
            return "(正常)";
        }
    }
}
