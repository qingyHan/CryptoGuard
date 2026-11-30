package com.crypto.api.service.support;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

class RealtimeRiskDecisionEngineTest {

    @Test
    void aClaimedBuySignalWithoutMeasuredConfidenceCannotBeExecuted() {
        Map<String, Object> confluence = confluence("STRONG_CONFLUENCE", "BUY", 82.0d, 0.0d, List.of());
        confluence.remove("confidence");
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT", new BigDecimal("100"), confluence, new BigDecimal("10000"), 1.0d);
        assertEquals("NO_TRADE", result.get("action"));
        assertNull(result.get("confidence"));
        assertNull(((Map<?, ?>) result.get("source")).get("confidence"));
        assertTrue(((List<?>) result.get("reasons")).contains("CONFLUENCE_NOT_ACTIONABLE=INSUFFICIENT_DATA"));
    }

    @Test
    void decideShouldExposePortfolioRiskAndPreTradeGate() {
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT",
                new BigDecimal("100"),
                confluence("STRONG_CONFLUENCE", "BUY", 82.0d, 0.0d, List.of()),
                new BigDecimal("10000"),
                1.0d);

        assertEquals("READY", result.get("decisionStatus"));
        assertEquals("OPEN_LONG", result.get("action"));

        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals("PASS", portfolioRisk.get("gateStatus"));
        assertEquals(new BigDecimal("5000.00"), portfolioRisk.get("projectedExposure"));
        assertEquals(new BigDecimal("66.00"), portfolioRisk.get("valueAtRisk95"));
        assertEquals(new BigDecimal("82.50"), portfolioRisk.get("expectedShortfall95"));

        Map<?, ?> preTradeGate = (Map<?, ?>) result.get("preTradeGate");
        assertEquals("PASS", preTradeGate.get("status"));
        assertEquals(true, preTradeGate.get("allowed"));
    }

    @Test
    void decideShouldBlockWhenProjectedPortfolioExposureBreachesLimit() {
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT",
                new BigDecimal("100"),
                confluence("STRONG_CONFLUENCE", "BUY", 82.0d, 30.0d, List.of()),
                new BigDecimal("10000"),
                1.0d);

        assertEquals("BLOCKED", result.get("decisionStatus"));
        assertEquals("NO_TRADE", result.get("action"));
        assertEquals("CRITICAL", result.get("riskLevel"));
        assertTrue(((List<?>) result.get("reasons"))
                .contains("PORTFOLIO_RISK_BLOCKED=EXPOSURE_LIMIT_EXCEEDED"));

        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals("BLOCK", portfolioRisk.get("gateStatus"));
        assertEquals(80.0d, portfolioRisk.get("projectedExposurePct"));

        Map<?, ?> orderIntent = (Map<?, ?>) result.get("orderIntent");
        assertEquals(new BigDecimal("0.00"), orderIntent.get("positionNotional"));
    }

    private Map<String, Object> confluence(
            String status,
            String signal,
            double confidence,
            double portfolioExposurePct,
            List<String> riskFlags) {
        Map<String, Object> confluence = new LinkedHashMap<>();
        confluence.put("status", status);
        confluence.put("signal", signal);
        confluence.put("dominantDirection", "BULLISH");
        confluence.put("confidence", confidence);
        confluence.put("availableCount", 4);
        confluence.put("expectedCount", 4);
        confluence.put("portfolioExposurePct", portfolioExposurePct);
        confluence.put("riskFlags", riskFlags);
        return confluence;
    }
}
