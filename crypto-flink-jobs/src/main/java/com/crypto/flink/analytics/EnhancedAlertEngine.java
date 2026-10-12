package com.crypto.flink.analytics;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.analytics.RealTimeAnalyzer.AnalysisResult;
import lombok.extern.slf4j.Slf4j;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 增强预警引擎
 * <p>
 * 基于 {@link AnalysisResult} 进行多维度异常检测，直接产出统一的 {@link AlertRecord}，
 * 统一承载价格突破、波动率和量能异常的告警输出契约，
 * 确保 {@code KafkaConsumerService} 可无差别反序列化所有预警。
 * </p>
 *
 * <h3>核心特性：</h3>
 * <ol>
 *   <li>多维度检测：价格突变、交易量异常、波动率、趋势反转、技术指标</li>
 *   <li>动态阈值：基于历史波动率自适应调整</li>
 *   <li>预警冷却：避免同一类型短时内重复预警</li>
 *   <li>智能降噪：过滤数据不足时的误报</li>
 * </ol> (重构于 2.1.0：统一输出 AlertRecord，消除内部枚举分裂)
 */
@Slf4j
public class EnhancedAlertEngine implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 预警冷却期（分钟）：同 symbol + 同类型在此时间内只触发一次 */
    private static final int ALERT_COOLDOWN_MINUTES = 5;

    private final AlertStateStore inMemoryStateStore = new InMemoryAlertStateStore();

    /** 调用计数，用于触发过期 recentAlerts 清理（每 100 次清理一次） */
    private int analyzeCount = 0;

    // ── 公共 API ────────────────────────────────────────────────────────────────

    /**
     * 分析并生成预警列表。
     *
     * @param analysis 来自 {@link RealTimeAnalyzer} 的实时分析结果
     * @return 本次分析触发的预警列表（可为空列表，不为 null）
     */
    public List<AlertRecord> analyzeAndAlert(AnalysisResult analysis) {
        return analyzeAndAlert(analysis, inMemoryStateStore);
    }

    /**
     * 使用外部状态存储分析并生成预警列表。
     * <p>
     * Flink 作业中可传入基于 Managed State 的实现，以保证冷却和阈值状态可 checkpoint/restore。
     * 单元测试和本地场景可继续使用默认内存状态。
     * </p>
     *
     * @param analysis   来自 {@link RealTimeAnalyzer} 的实时分析结果
     * @param stateStore 预警状态存储
     * @return 本次分析触发的预警列表
     */
    public List<AlertRecord> analyzeAndAlert(AnalysisResult analysis, AlertStateStore stateStore) {
        List<AlertRecord> alerts = new ArrayList<>();
        String symbol = analysis.getSymbol();
        AlertStateStore effectiveStateStore = stateStore == null ? inMemoryStateStore : stateStore;

        // 定期清理过期冷却记录，防止 Map 无限增长
        if (++analyzeCount % 100 == 0) {
            purgeExpiredAlerts(effectiveStateStore);
        }

        // 更新动态阈值
        updateThresholds(symbol, analysis, effectiveStateStore);

        // 1. 价格突变预警
        if (analysis.isPriceSpike()) {
            createAlert(symbol, AlertType.PRICE_SPIKE, AlertSeverity.HIGH,
                    String.format("价格突变：当前价格 %s，建议关注", analysis.getCurrentPrice()),
                    0.85, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        // 2. 交易量异常预警
        if (analysis.isVolumeAnomaly()) {
            createAlert(symbol, AlertType.VOLUME_ANOMALY, AlertSeverity.MEDIUM,
                    "交易量异常：交易量突增3倍以上",
                    0.75, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        // 3. 波动率预警
        if (analysis.getRiskLevel() == RealTimeAnalyzer.RiskLevel.EXTREME) {
            createAlert(symbol, AlertType.VOLATILITY_SURGE, AlertSeverity.CRITICAL,
                    String.format("极高波动率：%.4f，市场极不稳定", analysis.getVolatility()),
                    0.90, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        } else if (analysis.getRiskLevel() == RealTimeAnalyzer.RiskLevel.HIGH) {
            createAlert(symbol, AlertType.VOLATILITY_SURGE, AlertSeverity.MEDIUM,
                    String.format("高波动率：%.4f，注意风险", analysis.getVolatility()),
                    0.70, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        // 4. 趋势反转预警
        if (detectTrendReversal(symbol, analysis, effectiveStateStore)) {
            createAlert(symbol, AlertType.TREND_REVERSAL, AlertSeverity.HIGH,
                    String.format("趋势反转：%s (强度: %.1f%%)",
                            analysis.getTrend().getDescription(), analysis.getTrendStrength()),
                    0.80, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        // 5. RSI 超买/超卖预警
        if (analysis.getRsi() != null && analysis.getRsi() > 70) {
            createAlert(symbol, AlertType.RSI_OVERBOUGHT, AlertSeverity.MEDIUM,
                    String.format("RSI超买：%.2f，可能回调", analysis.getRsi()),
                    0.65, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        } else if (analysis.getRsi() != null && analysis.getRsi() < 30) {
            createAlert(symbol, AlertType.RSI_OVERSOLD, AlertSeverity.MEDIUM,
                    String.format("RSI超卖：%.2f，可能反弹", analysis.getRsi()),
                    0.65, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        // 6. 支撑位/压力位突破预警
        if (detectSupportBreak(analysis)) {
            createAlert(symbol, AlertType.SUPPORT_BREAK, AlertSeverity.HIGH,
                    String.format("跌破支撑位：%s < %s",
                            analysis.getCurrentPrice(), analysis.getSupportLevel()),
                            0.75, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }
        if (detectResistanceBreak(analysis)) {
            createAlert(symbol, AlertType.RESISTANCE_BREAK, AlertSeverity.MEDIUM,
                    String.format("突破压力位：%s > %s",
                            analysis.getCurrentPrice(), analysis.getResistanceLevel()),
                    0.70, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        // 7. 动量预警
        if (Math.abs(analysis.getMomentum()) > 5) {
            AlertSeverity severity = analysis.getMomentum() > 0 ? AlertSeverity.MEDIUM : AlertSeverity.HIGH;
            createAlert(symbol, AlertType.MOMENTUM_SHIFT, severity,
                    String.format("强劲动量：%.2f%%，市场活跃", analysis.getMomentum()),
                    0.60, analysis.getCurrentPrice(), null, analysis.getTimestamp(), effectiveStateStore).ifPresent(alerts::add);
        }

        return alerts;
    }

    // ── 内部方法 ────────────────────────────────────────────────────────────────

    /**
     * 创建预警 AlertRecord（含冷却期去重逻辑）。
     *
     * @param confidence  置信度（0-1）
     * @param currentPrice 触发时价格（可为 null）
     * @param changePercent 变化幅度（可为 null）
     * @return Optional.of(alertRecord) 若未在冷却期内，否则 Optional.empty()
     */
    private java.util.Optional<AlertRecord> createAlert(String symbol,
                                                         AlertType type,
                                                         AlertSeverity severity,
                                                         String message,
                                                         double confidence,
                                                         BigDecimal currentPrice,
                                                         BigDecimal changePercent,
                                                         String currentTimestamp,
                                                         AlertStateStore stateStore) {
        String cooldownKey = symbol + "_" + type.name();
        LocalDateTime now = alertTime(currentTimestamp);

        // 冷却期检查
        LocalDateTime lastAlert = stateStore.getRecentAlert(cooldownKey);
        if (lastAlert != null && now.minusMinutes(ALERT_COOLDOWN_MINUTES).isBefore(lastAlert)) {
            log.debug("预警冷却中，跳过: {}", cooldownKey);
            return java.util.Optional.empty();
        }
        stateStore.putRecentAlert(cooldownKey, now);

        // 计算综合评分：severity 权重 * confidence
        int severityScore = switch (severity) {
            case CRITICAL -> 100;
            case HIGH     -> 75;
            case MEDIUM   -> 50;
            case LOW      -> 25;
        };
        int score = (int) (severityScore * confidence);

        // confidence 和 score 存入 metadata（AlertRecord 标准字段中无此语义的字段）。
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("confidence", confidence);
        metadata.put("score", score);
        // 当前指标来自按 symbol 聚合的跨交易所成交 K 线，不代表任一单独交易所。
        metadata.put("marketScope", "COMPOSITE_TRADES");

        AlertRecord record = AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(type)
                .symbol(symbol)
                .sourceExchange("composite")
                .severity(severity)
                .triggerTime(now)
                .currentPrice(currentPrice)
                .changePercent(changePercent)
                .message(message)
                .metadata(metadata)
                .isRead(false)
                .createdAt(now)
                .build();

        log.info("生成预警: symbol={}, type={}, severity={}, message={}", symbol, type, severity, message);
        return java.util.Optional.of(record);
    }

    private LocalDateTime alertTime(String timestamp) {
        LocalDateTime parsed = DateTimeUtil.parseUtcDateTimeFlexible(timestamp);
        return parsed == null ? DateTimeUtil.nowUtc() : parsed;
    }

    /**
     * 清理过期的冷却记录，防止 Map 无限增长导致 OOM。
     */
    private void purgeExpiredAlerts(AlertStateStore stateStore) {
        LocalDateTime cutoff = DateTimeUtil.nowUtc().minusMinutes(ALERT_COOLDOWN_MINUTES * 2L);
        stateStore.removeRecentAlertsBefore(cutoff);
        log.debug("已清理过期预警冷却记录");
    }

    /**
     * 检测趋势反转：上涨→下跌 或 下跌→上涨，且趋势强度 > 50。
     */
    private boolean detectTrendReversal(String symbol, AnalysisResult current, AlertStateStore stateStore) {
        ThresholdConfig config = stateStore.getThresholdConfig(symbol);
        if (config == null) {
            return false;
        }
        RealTimeAnalyzer.TrendDirection prevTrend = config.getLastTrend();
        RealTimeAnalyzer.TrendDirection currTrend = current.getTrend();
        boolean reversed = (prevTrend == RealTimeAnalyzer.TrendDirection.UPTREND
                && currTrend == RealTimeAnalyzer.TrendDirection.DOWNTREND)
                || (prevTrend == RealTimeAnalyzer.TrendDirection.DOWNTREND
                && currTrend == RealTimeAnalyzer.TrendDirection.UPTREND);
        // 横盘/未知是“没有新方向”的状态，不能覆盖上一条有效趋势，
        // 否则 UP -> SIDEWAYS -> DOWN 会丢失真实反转。
        if (currTrend == RealTimeAnalyzer.TrendDirection.UPTREND
                || currTrend == RealTimeAnalyzer.TrendDirection.DOWNTREND) {
            config.setLastTrend(currTrend);
        }
        stateStore.putThresholdConfig(symbol, config);
        return reversed && current.getTrendStrength() > 50;
    }

    /**
     * 检测跌破支撑位（价格 < 支撑位 * 0.995）。
     */
    private boolean detectSupportBreak(AnalysisResult analysis) {
        if (analysis.getCurrentPrice() == null || analysis.getSupportLevel() == null
                || analysis.getSupportLevel().compareTo(BigDecimal.ZERO) == 0) {
            return false;
        }
        return analysis.getCurrentPrice()
                .compareTo(analysis.getSupportLevel().multiply(new BigDecimal("0.995"))) < 0;
    }

    /**
     * 检测突破压力位（价格 > 压力位 * 1.005）。
     */
    private boolean detectResistanceBreak(AnalysisResult analysis) {
        if (analysis.getCurrentPrice() == null || analysis.getResistanceLevel() == null
                || analysis.getResistanceLevel().compareTo(BigDecimal.ZERO) == 0) {
            return false;
        }
        return analysis.getCurrentPrice()
                .compareTo(analysis.getResistanceLevel().multiply(new BigDecimal("1.005"))) > 0;
    }

    /**
     * 更新动态阈值配置（目前记录趋势方向，用于趋势反转检测）。
     */
    private void updateThresholds(String symbol, AnalysisResult analysis, AlertStateStore stateStore) {
        ThresholdConfig config = stateStore.getThresholdConfig(symbol);
        if (config == null) {
            config = new ThresholdConfig();
        }
        config.updateVolatility(analysis.getVolatility());
        stateStore.putThresholdConfig(symbol, config);
    }

    // ── 内部辅助类 ───────────────────────────────────────────────────────────────

    /**
     * 动态阈值配置（按 symbol 维护一份，用于自适应检测）。
     */
    public interface AlertStateStore extends Serializable {
        LocalDateTime getRecentAlert(String cooldownKey);

        void putRecentAlert(String cooldownKey, LocalDateTime triggerTime);

        void removeRecentAlertsBefore(LocalDateTime cutoff);

        ThresholdConfig getThresholdConfig(String symbol);

        void putThresholdConfig(String symbol, ThresholdConfig config);
    }

    private static class InMemoryAlertStateStore implements AlertStateStore {
        private static final long serialVersionUID = 1L;

        private final Map<String, LocalDateTime> recentAlerts = new HashMap<>();
        private final Map<String, ThresholdConfig> thresholdConfigs = new HashMap<>();

        @Override
        public LocalDateTime getRecentAlert(String cooldownKey) {
            return recentAlerts.get(cooldownKey);
        }

        @Override
        public void putRecentAlert(String cooldownKey, LocalDateTime triggerTime) {
            recentAlerts.put(cooldownKey, triggerTime);
        }

        @Override
        public void removeRecentAlertsBefore(LocalDateTime cutoff) {
            recentAlerts.entrySet().removeIf(entry -> entry.getValue() != null && entry.getValue().isBefore(cutoff));
        }

        @Override
        public ThresholdConfig getThresholdConfig(String symbol) {
            return thresholdConfigs.get(symbol);
        }

        @Override
        public void putThresholdConfig(String symbol, ThresholdConfig config) {
            thresholdConfigs.put(symbol, config);
        }
    }

    public static class ThresholdConfig implements Serializable {
        private static final long serialVersionUID = 1L;

        private double avgVolatility;
        private int volatilitySamples = 0;
        private RealTimeAnalyzer.TrendDirection lastTrend = RealTimeAnalyzer.TrendDirection.UNKNOWN;

        public RealTimeAnalyzer.TrendDirection getLastTrend() {
            return lastTrend;
        }

        public void setLastTrend(RealTimeAnalyzer.TrendDirection lastTrend) {
            this.lastTrend = lastTrend;
        }

        public void updateVolatility(double newVolatility) {
            avgVolatility = (avgVolatility * volatilitySamples + newVolatility) / (volatilitySamples + 1);
            volatilitySamples++;
        }

        @SuppressWarnings("unused")
        public double getAvgVolatility() {
            return avgVolatility;
        }
    }
}
