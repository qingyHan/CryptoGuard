package com.crypto.flink.analytics;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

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
}
