package com.crypto.api.service.support;

import com.crypto.api.service.risk.AccountPositionProvider.AccountSnapshot;
import com.crypto.api.service.risk.RiskExecutionPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

class RealtimeRiskDecisionEngineTest {

    private static final BigDecimal EQUITY = new BigDecimal("10000");
    private static final RiskExecutionPolicy DEFAULT_POLICY = policy("50", "65");

    @Test
    void aClaimedBuySignalWithoutMeasuredConfidenceCannotBeExecuted() {
        Map<String, Object> confluence = buySignal();
        confluence.remove("confidence");
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT", new BigDecimal("100"), confluence, DEFAULT_POLICY, snapshot("0"));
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
                buySignal(),
                DEFAULT_POLICY,
                snapshot("0"));

        assertEquals("READY", result.get("decisionStatus"));
        assertEquals("OPEN_LONG", result.get("action"));

        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals("PASS", portfolioRisk.get("gateStatus"));
        assertEquals(new BigDecimal("0.00"), portfolioRisk.get("currentExposure"));
        assertEquals(new BigDecimal("5000.00"), portfolioRisk.get("projectedExposure"));
        assertEquals(new BigDecimal("66.00"), portfolioRisk.get("valueAtRisk95"));
        assertEquals(new BigDecimal("82.50"), portfolioRisk.get("expectedShortfall95"));

        Map<?, ?> preTradeGate = (Map<?, ?>) result.get("preTradeGate");
        assertEquals("PASS", preTradeGate.get("status"));
        assertEquals(true, preTradeGate.get("allowed"));
    }

    @Test
    void decideShouldBlockWhenProjectedPortfolioExposureBreachesLimit() {
        Map<String, Object> confluence = buySignal();
        confluence.put("portfolioExposurePct", 0.0d);
        confluence.put("portfolioExposureRatio", 0.0d);
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT",
                new BigDecimal("100"),
                confluence,
                DEFAULT_POLICY,
                snapshot("3000"));

        assertEquals("BLOCKED", result.get("decisionStatus"));
        assertEquals("NO_TRADE", result.get("action"));
        assertEquals("CRITICAL", result.get("riskLevel"));
        assertTrue(((List<?>) result.get("reasons"))
                .contains("PORTFOLIO_RISK_BLOCKED=EXPOSURE_LIMIT_EXCEEDED"));

        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals("BLOCK", portfolioRisk.get("gateStatus"));
        assertEquals(new BigDecimal("80.0000"), portfolioRisk.get("projectedExposurePct"));

        Map<?, ?> orderIntent = (Map<?, ?>) result.get("orderIntent");
        assertEquals(new BigDecimal("0.00"), orderIntent.get("positionNotional"));
    }

    @Test
    void selectedThresholdsWarnAtTheLimitAndBlockBeforeDisplayRounding() {
        RiskExecutionPolicy policy = policy("10", "55");
        Map<String, Object> atLimit = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT", new BigDecimal("100"), buySignal(), policy, snapshot("500"));
        Map<?, ?> riskAtLimit = (Map<?, ?>) atLimit.get("portfolioRisk");
        assertEquals("WARN", riskAtLimit.get("gateStatus"));
        assertEquals("READY", atLimit.get("decisionStatus"));
        assertEquals(List.of("EXPOSURE_WARN_THRESHOLD"), riskAtLimit.get("gateReasons"));
        assertEquals(new BigDecimal("10"), riskAtLimit.get("exposureWarnPct"));
        assertEquals(new BigDecimal("55"), riskAtLimit.get("exposureLimitPct"));

        Map<String, Object> overLimit = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT", new BigDecimal("100"), buySignal(), policy, snapshot("500.000001"));
        Map<?, ?> riskOverLimit = (Map<?, ?>) overLimit.get("portfolioRisk");
        assertEquals(new BigDecimal("55.0000"), riskOverLimit.get("projectedExposurePct"));
        assertEquals("BLOCK", riskOverLimit.get("gateStatus"));
        assertEquals("NO_TRADE", overLimit.get("action"));
    }

    @Test
    void doesNotCapObservedExposureAtOneHundredPercent() {
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT", new BigDecimal("100"), buySignal(), policy("120", "155"), snapshot("11000"));

        assertEquals("BLOCKED", result.get("decisionStatus"));
        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals(new BigDecimal("110.0000"), portfolioRisk.get("currentExposurePct"));
        assertEquals(new BigDecimal("160.0000"), portfolioRisk.get("projectedExposurePct"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0000001", "0.001"})
    void blocksWhenOrderQuantityOrDisplayedNotionalIsZero(String accountEquity) {
        BigDecimal equity = new BigDecimal(accountEquity);
        Map<String, Object> result = decideWithZeroExposure(new BigDecimal("100"), equity, 1.0d, "65");

        assertEquals("BLOCKED", result.get("decisionStatus"));
        assertEquals("NO_TRADE", result.get("action"));
        assertEquals(List.of("ORDER_BELOW_PRECISION"), result.get("reasons"));
        Map<?, ?> gate = (Map<?, ?>) result.get("preTradeGate");
        assertEquals("BLOCK", gate.get("status"));
        assertEquals(false, gate.get("allowed"));
        assertEquals("ORDER_BELOW_PRECISION", gate.get("primaryReason"));
        Map<?, ?> order = (Map<?, ?>) result.get("orderIntent");
        assertEquals(new BigDecimal("0.00000000"), order.get("positionSize"));
        assertEquals(new BigDecimal("0.00"), order.get("positionNotional"));
    }

    @ParameterizedTest
    @CsvSource({"30,1.0,true", "120,0.1,false"})
    void highPriceQuantityRoundsDownUnderBothSizingConstraints(
            String accountEquity, double riskPct, boolean capped) {
        BigDecimal price = new BigDecimal("1000000000");
        BigDecimal equity = new BigDecimal(accountEquity);
        Map<String, Object> result = decideWithZeroExposure(price, equity, riskPct, "65");

        assertEquals("READY", result.get("decisionStatus"));
        assertEquals("OPEN_LONG", result.get("action"));
        Map<?, ?> order = (Map<?, ?>) result.get("orderIntent");
        assertEquals(new BigDecimal("0.00000001"), order.get("positionSize"));
        assertEquals(new BigDecimal("10.00"), order.get("positionNotional"));
        assertEquals(new BigDecimal("0.08"), order.get("maxLossAmount"));
        assertEquals(capped, order.get("cappedByMaxNotional"));
        BigDecimal actualNotional = price.multiply((BigDecimal) order.get("positionSize"));
        assertTrue(actualNotional.compareTo(equity.multiply(new BigDecimal("0.5"))) <= 0);
        BigDecimal actualLoss = actualNotional.multiply(new BigDecimal("0.008"));
        assertTrue(actualLoss.compareTo(equity.multiply(BigDecimal.valueOf(riskPct).movePointLeft(2))) <= 0);
    }

    @Test
    void exposureGateUsesExactQuantityTimesPriceBeforeMoneyFormatting() {
        BigDecimal priceAndEquity = new BigDecimal("100.008");
        Map<String, Object> result = decideWithZeroExposure(priceAndEquity, priceAndEquity, 1.0d, "49.9999");

        assertEquals("BLOCKED", result.get("decisionStatus"));
        assertEquals("NO_TRADE", result.get("action"));
        assertEquals(List.of("PORTFOLIO_RISK_BLOCKED=EXPOSURE_LIMIT_EXCEEDED"), result.get("reasons"));
        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals(new BigDecimal("50.00"), portfolioRisk.get("projectedExposure"));
        assertEquals(new BigDecimal("50.0000"), portfolioRisk.get("projectedExposurePct"));
    }

    @ParameterizedTest
    @MethodSource("unavailableSnapshots")
    void unknownPositionNeverPassesAndPreservesMarketEvidence(AccountSnapshot accountSnapshot) {
        Map<String, Object> confluence = buySignal();
        confluence.put("portfolioExposurePct", 0.0d);
        Map<String, Object> result = RealtimeRiskDecisionEngine.decide(
                "BTC-USDT", new BigDecimal("100"), confluence, DEFAULT_POLICY, accountSnapshot);

        assertEquals("WATCH_ONLY", result.get("decisionStatus"));
        assertEquals("NO_TRADE", result.get("action"));
        assertEquals("LONG", result.get("side"));
        assertEquals(82.0d, result.get("confidence"));
        Map<?, ?> source = (Map<?, ?>) result.get("source");
        assertEquals("BUY", source.get("confluenceSignal"));
        assertEquals("BULLISH", source.get("dominantDirection"));
        assertEquals(82.0d, source.get("confidence"));
        Map<?, ?> gate = (Map<?, ?>) result.get("preTradeGate");
        assertEquals("UNKNOWN", gate.get("status"));
        assertEquals(false, gate.get("allowed"));
        assertEquals("ACCOUNT_POSITION_UNKNOWN", gate.get("primaryReason"));
        assertTrue(((List<?>) result.get("reasons")).contains("ACCOUNT_POSITION_UNKNOWN"));
        Map<?, ?> portfolioRisk = (Map<?, ?>) result.get("portfolioRisk");
        assertEquals("UNKNOWN", portfolioRisk.get("gateStatus"));
        assertNull(portfolioRisk.get("currentExposure"));
        assertNull(portfolioRisk.get("currentExposurePct"));
        assertNull(portfolioRisk.get("projectedExposure"));
        assertNull(portfolioRisk.get("projectedExposurePct"));
        assertNull(portfolioRisk.get("riskBudget"));
        assertNull(portfolioRisk.get("valueAtRisk95"));
        assertNull(portfolioRisk.get("expectedShortfall95"));
        Map<?, ?> profile = (Map<?, ?>) result.get("riskProfile");
        assertNull(profile.get("accountEquity"));
        assertNull(profile.get("riskAmount"));
        assertNull(profile.get("effectiveRiskAmount"));
        assertNull(profile.get("maxNotional"));
    }

    static Stream<AccountSnapshot> unavailableSnapshots() {
        return Stream.of(
                null,
                new AccountSnapshot(false, "TEST", EQUITY, BigDecimal.ZERO, Map.of()),
                new AccountSnapshot(true, "TEST", null, BigDecimal.ZERO, Map.of()),
                new AccountSnapshot(true, "TEST", BigDecimal.ZERO, BigDecimal.ZERO, Map.of()),
                new AccountSnapshot(true, "TEST", EQUITY, null, Map.of()),
                snapshot("-1"));
    }

    private static RiskExecutionPolicy policy(String warn, String limit) {
        return new RiskExecutionPolicy(EQUITY, 1.0d, new BigDecimal(warn), new BigDecimal(limit));
    }

    private static AccountSnapshot snapshot(String exposure) {
        return new AccountSnapshot(true, "TEST", EQUITY, new BigDecimal(exposure), Map.of());
    }

    private static Map<String, Object> decideWithZeroExposure(
            BigDecimal price, BigDecimal equity, double riskPct, String exposureLimitPct) {
        var policy = new RiskExecutionPolicy(equity, riskPct, new BigDecimal("20"), new BigDecimal(exposureLimitPct));
        var snapshot = new AccountSnapshot(true, "TEST", equity, BigDecimal.ZERO, Map.of());
        return RealtimeRiskDecisionEngine.decide("BTC-USDT", price, buySignal(), policy, snapshot);
    }

    private static Map<String, Object> buySignal() {
        Map<String, Object> confluence = new LinkedHashMap<>();
        confluence.put("status", "STRONG_CONFLUENCE");
        confluence.put("signal", "BUY");
        confluence.put("dominantDirection", "BULLISH");
        confluence.put("confidence", 82.0d);
        confluence.put("availableCount", 4);
        confluence.put("expectedCount", 4);
        confluence.put("riskFlags", List.of());
        return confluence;
    }
}
