package com.crypto.flink.analytics;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnhancedAlertEngineTest {

    @Test
    void analyzeAndAlert_emitsTrendReversalWhenTrendActuallyChanges() {
        EnhancedAlertEngine engine = new EnhancedAlertEngine();

        engine.analyzeAndAlert(buildAnalysis(RealTimeAnalyzer.TrendDirection.UPTREND, 60.0));
        List<AlertRecord> alerts = engine.analyzeAndAlert(
                buildAnalysis(RealTimeAnalyzer.TrendDirection.DOWNTREND, 65.0));

        assertEquals(1L, alerts.stream()
                .filter(alert -> alert.getAlertType() == AlertType.TREND_REVERSAL)
                .count());
    }

    @Test
    void analyzeAndAlert_doesNotTreatRepeatedTrendAsReversal() {
        EnhancedAlertEngine engine = new EnhancedAlertEngine();

        engine.analyzeAndAlert(buildAnalysis(RealTimeAnalyzer.TrendDirection.UPTREND, 60.0));
        List<AlertRecord> alerts = engine.analyzeAndAlert(
                buildAnalysis(RealTimeAnalyzer.TrendDirection.UPTREND, 70.0));

        assertTrue(alerts.stream().noneMatch(alert -> alert.getAlertType() == AlertType.TREND_REVERSAL));
    }

    @Test
    void analyzeAndAlert_usesExternalStateStoreForCooldown() {
        InMemoryStateStore stateStore = new InMemoryStateStore();
        EnhancedAlertEngine firstEngine = new EnhancedAlertEngine();
        EnhancedAlertEngine secondEngine = new EnhancedAlertEngine();

        List<AlertRecord> firstAlerts = firstEngine.analyzeAndAlert(buildRsiAnalysis(80.0), stateStore);
        List<AlertRecord> secondAlerts = secondEngine.analyzeAndAlert(buildRsiAnalysis(80.0), stateStore);

        assertEquals(1L, firstAlerts.stream()
                .filter(alert -> alert.getAlertType() == AlertType.RSI_OVERBOUGHT)
                .count());
        assertTrue(secondAlerts.stream().noneMatch(alert -> alert.getAlertType() == AlertType.RSI_OVERBOUGHT));
    }

    private RealTimeAnalyzer.AnalysisResult buildAnalysis(RealTimeAnalyzer.TrendDirection trend, double strength) {
        RealTimeAnalyzer.AnalysisResult result = new RealTimeAnalyzer.AnalysisResult();
        result.setSymbol("BTC-USDT");
        result.setCurrentPrice(new BigDecimal("100000"));
        result.setTrend(trend);
        result.setTrendStrength(strength);
        result.setRiskLevel(RealTimeAnalyzer.RiskLevel.LOW);
        result.setSupportLevel(new BigDecimal("99000"));
        result.setResistanceLevel(new BigDecimal("101000"));
        result.setVolatility(0.002);
        result.setMomentum(0.0);
        result.setRsi(50.0);
        return result;
    }

    private RealTimeAnalyzer.AnalysisResult buildRsiAnalysis(double rsi) {
        RealTimeAnalyzer.AnalysisResult result = buildAnalysis(RealTimeAnalyzer.TrendDirection.UPTREND, 40.0);
        result.setRsi(rsi);
        return result;
    }

    private static final class InMemoryStateStore implements EnhancedAlertEngine.AlertStateStore {
        private final Map<String, LocalDateTime> recentAlerts = new HashMap<>();
        private final Map<String, EnhancedAlertEngine.ThresholdConfig> thresholdConfigs = new HashMap<>();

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
        public EnhancedAlertEngine.ThresholdConfig getThresholdConfig(String symbol) {
            return thresholdConfigs.get(symbol);
        }

        @Override
        public void putThresholdConfig(String symbol, EnhancedAlertEngine.ThresholdConfig config) {
            thresholdConfigs.put(symbol, config);
        }
    }
}
