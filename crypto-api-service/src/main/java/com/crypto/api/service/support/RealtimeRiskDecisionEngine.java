package com.crypto.api.service.support;

import com.crypto.api.service.risk.AccountPositionProvider.AccountSnapshot;
import com.crypto.api.service.risk.RiskExecutionPolicy;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure calculation engine for advisory execution intent based on market and account evidence.
 * Live execution requires a separate account adapter and snapshot freshness contract.
 */
public final class RealtimeRiskDecisionEngine {

    private static final double MIN_CONFIDENCE = 45.0d;
    private static final double MAX_NOTIONAL_RATIO = 0.5d;
    private static final double REWARD_RISK_RATIO = 2.0d;
    private static final int POSITION_SIZE_SCALE = 8;
    private static final String ACCOUNT_POSITION_UNKNOWN = "ACCOUNT_POSITION_UNKNOWN";
    private static final String ORDER_BELOW_PRECISION = "ORDER_BELOW_PRECISION";
    private static final double VAR_95_MULTIPLIER = 1.65d;
    private static final double EXPECTED_SHORTFALL_MULTIPLIER = 1.25d;

    private RealtimeRiskDecisionEngine() {
    }

    public static Map<String, Object> decide(
            String symbol,
            BigDecimal currentPrice,
            Map<String, Object> confluence,
            RiskExecutionPolicy policy,
            AccountSnapshot accountSnapshot) {

        BigDecimal equity = policy.accountEquity();
        double riskPct = policy.riskPct();
        boolean hasAccountEvidence = accountSnapshot != null && accountSnapshot.hasPositionEvidence();
        Double measuredConfidence = MonitoringUtils.toNullableDouble(value(confluence, "confidence"));
        if (measuredConfidence != null && (measuredConfidence < 0.0d || measuredConfidence > 100.0d)) {
            measuredConfidence = null;
        }
        double confidence = measuredConfidence == null ? 0.0d : measuredConfidence;
        String status = measuredConfidence == null ? "INSUFFICIENT_DATA"
                : stringValue(value(confluence, "status"), "INSUFFICIENT_DATA");
        String signal = stringValue(value(confluence, "signal"), "HOLD");
        String dominantDirection = stringValue(value(confluence, "dominantDirection"), "NEUTRAL");
        List<String> riskFlags = stringList(value(confluence, "riskFlags"));

        BigDecimal entryPrice = currentPrice == null ? BigDecimal.ZERO : currentPrice;
        boolean validPrice = entryPrice.compareTo(BigDecimal.ZERO) > 0;
        String side = resolveSide(signal);

        List<String> reasons = new ArrayList<>();
        if (!validPrice) {
            reasons.add("INVALID_PRICE");
        }
        if ("FLAT".equals(side)) {
            reasons.add("NO_DIRECTIONAL_SIGNAL");
        }
        if (!isTradableStatus(status)) {
            reasons.add("CONFLUENCE_NOT_ACTIONABLE=" + status);
        }
        if (measuredConfidence != null && confidence < MIN_CONFIDENCE) {
            reasons.add("CONFIDENCE_BELOW_MIN=" + roundDouble(confidence));
        }
        if (hasBlockingRiskFlag(riskFlags)) {
            reasons.add("RISK_FLAG_BLOCKED");
        }

        boolean preliminaryActionable = reasons.isEmpty() && hasAccountEvidence;
        double sizeMultiplier = preliminaryActionable ? sizeMultiplier(status, riskFlags) : 0.0d;
        double stopDistanceBps = stopDistanceBps(status, riskFlags);

        OrderMath tentativeOrder = preliminaryActionable
                ? calculateOrder(side, entryPrice, equity, riskPct, sizeMultiplier, stopDistanceBps)
                : OrderMath.noTrade(entryPrice);
        boolean orderBelowPrecision = preliminaryActionable && !tentativeOrder.hasRepresentableSize();
        BigDecimal currentExposure = hasAccountEvidence ? accountSnapshot.currentExposure() : null;
        Map<String, Object> portfolioRisk = buildPortfolioRisk(
                currentExposure, tentativeOrder, policy, riskFlags, orderBelowPrecision);
        Map<String, Object> preTradeGate = buildPreTradeGate(portfolioRisk);
        if (!hasAccountEvidence) {
            reasons.add(ACCOUNT_POSITION_UNKNOWN);
        } else if (orderBelowPrecision) {
            reasons.add(ORDER_BELOW_PRECISION);
        } else if (preliminaryActionable && !Boolean.TRUE.equals(preTradeGate.get("allowed"))) {
            reasons.add("PORTFOLIO_RISK_BLOCKED=" + preTradeGate.get("primaryReason"));
        }

        boolean actionable = reasons.isEmpty();
        OrderMath order = actionable ? tentativeOrder : OrderMath.noTrade(entryPrice);

        String decisionStatus = resolveDecisionStatus(actionable, validPrice, reasons);
        String action = actionable ? ("LONG".equals(side) ? "OPEN_LONG" : "OPEN_SHORT") : "NO_TRADE";
        String riskLevel = riskLevel(decisionStatus, status, riskFlags, confidence,
                order.cappedByMaxNotional(), String.valueOf(preTradeGate.get("status")));

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("confluenceStatus", status);
        source.put("confluenceSignal", signal);
        source.put("dominantDirection", measuredConfidence == null ? null : dominantDirection);
        source.put("confidence", measuredConfidence == null ? null : roundDouble(confidence));
        source.put("availableCount", valueOrDefault(confluence, "availableCount", 0));
        source.put("expectedCount", valueOrDefault(confluence, "expectedCount", 4));
        source.put("riskFlags", riskFlags);

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("accountEquity", hasAccountEvidence ? scaleMoney(equity) : null);
        profile.put("riskPct", roundDouble(riskPct));
        profile.put("riskAmount", portfolioRisk.get("riskBudget"));
        profile.put("effectiveRiskAmount", hasAccountEvidence ? scaleMoney(order.maxLossAmount()) : null);
        profile.put("minConfidence", MIN_CONFIDENCE);
        profile.put("maxNotionalRatio", MAX_NOTIONAL_RATIO);
        profile.put("maxNotional", hasAccountEvidence
                ? scaleMoney(equity.multiply(BigDecimal.valueOf(MAX_NOTIONAL_RATIO))) : null);
        profile.put("portfolioExposureWarnPct", policy.exposureWarnPct());
        profile.put("portfolioExposureLimitPct", policy.exposureLimitPct());
        profile.put("rewardRiskRatio", REWARD_RISK_RATIO);
        profile.put("stopDistanceBps", roundDouble(stopDistanceBps));
        profile.put("sizeMultiplier", roundDouble(sizeMultiplier));

        Map<String, Object> position = new LinkedHashMap<>();
        position.put("side", side);
        position.put("entryPrice", scalePrice(entryPrice));
        position.put("quantity", order.positionSize());
        position.put("notional", scaleMoney(order.positionNotional()));
        position.put("maxLossAmount", scaleMoney(order.maxLossAmount()));

        Map<String, Object> orderIntent = new LinkedHashMap<>();
        orderIntent.put("action", action);
        orderIntent.put("side", side);
        orderIntent.put("entryPrice", scalePrice(entryPrice));
        orderIntent.put("stopLossPrice", scalePrice(order.stopLossPrice()));
        orderIntent.put("takeProfitPrice", scalePrice(order.takeProfitPrice()));
        orderIntent.put("positionSize", order.positionSize());
        orderIntent.put("positionNotional", scaleMoney(order.positionNotional()));
        orderIntent.put("maxLossAmount", scaleMoney(order.maxLossAmount()));
        orderIntent.put("riskRewardRatio", REWARD_RISK_RATIO);
        orderIntent.put("cappedByMaxNotional", order.cappedByMaxNotional());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("symbol", symbol);
        result.put("decisionStatus", decisionStatus);
        result.put("riskLevel", riskLevel);
        result.put("action", action);
        result.put("side", side);
        result.put("signal", signal);
        result.put("confidence", measuredConfidence == null ? null : roundDouble(confidence));
        result.put("reasons", reasons);
        result.put("source", source);
        result.put("riskProfile", profile);
        result.put("portfolioRisk", portfolioRisk);
        result.put("preTradeGate", preTradeGate);
        result.put("position", position);
        result.put("orderIntent", orderIntent);
        result.put("generatedAt", DateTimeUtil.nowUtc());
        return result;
    }

    private static OrderMath calculateOrder(
            String side,
            BigDecimal entryPrice,
            BigDecimal equity,
            double riskPct,
            double sizeMultiplier,
            double stopDistanceBps) {

        BigDecimal stopLoss = stopLossPrice(side, entryPrice, stopDistanceBps);
        BigDecimal takeProfit = takeProfitPrice(side, entryPrice, stopDistanceBps * REWARD_RISK_RATIO);
        BigDecimal perUnitRisk = entryPrice.subtract(stopLoss).abs();
        if (perUnitRisk.compareTo(BigDecimal.ZERO) <= 0) {
            return OrderMath.noTrade(entryPrice);
        }

        BigDecimal riskAmount = equity
                .multiply(BigDecimal.valueOf(riskPct).movePointLeft(2))
                .multiply(BigDecimal.valueOf(sizeMultiplier));
        BigDecimal maxNotional = equity.multiply(BigDecimal.valueOf(MAX_NOTIONAL_RATIO));

        boolean capped = riskAmount.multiply(entryPrice).compareTo(maxNotional.multiply(perUnitRisk)) > 0;
        BigDecimal finalQuantity = capped
                ? maxNotional.divide(entryPrice, POSITION_SIZE_SCALE, RoundingMode.DOWN)
                : riskAmount.divide(perUnitRisk, POSITION_SIZE_SCALE, RoundingMode.DOWN);

        return new OrderMath(
                stopLoss,
                takeProfit,
                finalQuantity,
                finalQuantity.multiply(entryPrice),
                finalQuantity.multiply(perUnitRisk),
                capped);
    }

    private static String resolveSide(String signal) {
        if ("BUY".equalsIgnoreCase(signal)) {
            return "LONG";
        }
        if ("SELL".equalsIgnoreCase(signal)) {
            return "SHORT";
        }
        return "FLAT";
    }

    private static boolean isTradableStatus(String status) {
        return "STRONG_CONFLUENCE".equals(status) || "CONFLUENCE".equals(status);
    }

    private static boolean hasBlockingRiskFlag(List<String> riskFlags) {
        return riskFlags.stream().anyMatch(flag ->
                flag.contains("SHORT_TERM_DIVERGENCE")
                        || flag.contains("LOW_CONFIDENCE")
                        || flag.contains("MISSING_TIMEFRAMES"));
    }

    private static double sizeMultiplier(String status, List<String> riskFlags) {
        double multiplier = "STRONG_CONFLUENCE".equals(status) ? 1.0d : 0.7d;
        if (riskFlags.stream().anyMatch(flag -> flag.contains("OVERBOUGHT") || flag.contains("OVERSOLD"))) {
            multiplier *= 0.8d;
        }
        return multiplier;
    }

    private static double stopDistanceBps(String status, List<String> riskFlags) {
        double bps = "STRONG_CONFLUENCE".equals(status) ? 80.0d : 100.0d;
        if (riskFlags.stream().anyMatch(flag -> flag.contains("OVERBOUGHT") || flag.contains("OVERSOLD"))) {
            bps += 20.0d;
        }
        return bps;
    }

    private static BigDecimal stopLossPrice(String side, BigDecimal entryPrice, double stopDistanceBps) {
        BigDecimal multiplier = BigDecimal.valueOf(stopDistanceBps / 10000.0d);
        if ("SHORT".equals(side)) {
            return entryPrice.multiply(BigDecimal.ONE.add(multiplier));
        }
        return entryPrice.multiply(BigDecimal.ONE.subtract(multiplier));
    }

    private static BigDecimal takeProfitPrice(String side, BigDecimal entryPrice, double takeDistanceBps) {
        BigDecimal multiplier = BigDecimal.valueOf(takeDistanceBps / 10000.0d);
        if ("SHORT".equals(side)) {
            return entryPrice.multiply(BigDecimal.ONE.subtract(multiplier));
        }
        return entryPrice.multiply(BigDecimal.ONE.add(multiplier));
    }

    private static String resolveDecisionStatus(boolean actionable, boolean validPrice, List<String> reasons) {
        if (actionable) {
            return "READY";
        }
        if (!validPrice) {
            return "BLOCKED";
        }
        if (reasons.stream().anyMatch(reason ->
                reason.startsWith("RISK_FLAG_BLOCKED")
                        || reason.startsWith("PORTFOLIO_RISK_BLOCKED")
                        || ORDER_BELOW_PRECISION.equals(reason))) {
            return "BLOCKED";
        }
        return "WATCH_ONLY";
    }

    private static String riskLevel(
            String decisionStatus,
            String status,
            List<String> riskFlags,
            double confidence,
            boolean cappedByMaxNotional,
            String preTradeGateStatus) {
        if ("BLOCKED".equals(decisionStatus)) {
            return "CRITICAL";
        }
        if ("BLOCK".equals(preTradeGateStatus)) {
            return "CRITICAL";
        }
        if ("WATCH_ONLY".equals(decisionStatus)) {
            return "HIGH";
        }
        if ("WARN".equals(preTradeGateStatus)
                || cappedByMaxNotional || "CONFLUENCE".equals(status)
                || confidence < 70.0d
                || !riskFlags.isEmpty()) {
            return "MEDIUM";
        }
        return "LOW";
    }

    private static Object value(Map<String, Object> map, String key) {
        return map == null ? null : map.get(key);
    }

    private static Object valueOrDefault(Map<String, Object> map, String key, Object fallback) {
        Object value = value(map, key);
        return value == null ? fallback : value;
    }

    private static Map<String, Object> buildPortfolioRisk(
            BigDecimal currentExposure,
            OrderMath tentativeOrder,
            RiskExecutionPolicy policy,
            List<String> riskFlags,
            boolean orderBelowPrecision) {
        BigDecimal equity = policy.accountEquity();
        BigDecimal projectedExposure = null;
        BigDecimal valueAtRisk95 = null;
        BigDecimal expectedShortfall95 = null;
        BigDecimal riskBudget = null;
        double correlationMultiplier = correlationMultiplier(riskFlags);
        List<String> gateReasons = new ArrayList<>();
        String gateStatus = "UNKNOWN";
        if (currentExposure == null) {
            gateReasons.add(ACCOUNT_POSITION_UNKNOWN);
        } else {
            if (orderBelowPrecision) {
                gateReasons.add(ORDER_BELOW_PRECISION);
            }
            projectedExposure = currentExposure.add(tentativeOrder.positionNotional());
            BigDecimal projectedExposureTimes100 = projectedExposure.movePointRight(2);
            if (projectedExposureTimes100.compareTo(equity.multiply(policy.exposureLimitPct())) > 0) {
                gateReasons.add("EXPOSURE_LIMIT_EXCEEDED");
            } else if (projectedExposureTimes100.compareTo(equity.multiply(policy.exposureWarnPct())) > 0) {
                gateReasons.add("EXPOSURE_WARN_THRESHOLD");
            }
            valueAtRisk95 = tentativeOrder.maxLossAmount()
                    .multiply(BigDecimal.valueOf(VAR_95_MULTIPLIER))
                    .multiply(BigDecimal.valueOf(correlationMultiplier));
            expectedShortfall95 = valueAtRisk95.multiply(BigDecimal.valueOf(EXPECTED_SHORTFALL_MULTIPLIER));
            riskBudget = equity.multiply(BigDecimal.valueOf(policy.riskPct()).movePointLeft(2));
            if (valueAtRisk95.compareTo(riskBudget) > 0) {
                gateReasons.add("VAR_EXCEEDS_RISK_BUDGET");
            }
            if (correlationMultiplier > 1.0d) {
                gateReasons.add("CORRELATION_STRESS_MULTIPLIER");
            }
            gateStatus = orderBelowPrecision || gateReasons.contains("EXPOSURE_LIMIT_EXCEEDED") ? "BLOCK"
                    : gateReasons.isEmpty() ? "PASS" : "WARN";
        }

        Map<String, Object> portfolioRisk = new LinkedHashMap<>();
        portfolioRisk.put("currentExposure", scaleMoney(currentExposure));
        portfolioRisk.put("projectedExposure", scaleMoney(projectedExposure));
        portfolioRisk.put("currentExposurePct", pctOfEquity(currentExposure, equity));
        portfolioRisk.put("projectedExposurePct", pctOfEquity(projectedExposure, equity));
        portfolioRisk.put("exposureWarnPct", policy.exposureWarnPct());
        portfolioRisk.put("exposureLimitPct", policy.exposureLimitPct());
        portfolioRisk.put("valueAtRisk95", scaleMoney(valueAtRisk95));
        portfolioRisk.put("valueAtRiskPct", pctOfEquity(valueAtRisk95, equity));
        portfolioRisk.put("expectedShortfall95", scaleMoney(expectedShortfall95));
        portfolioRisk.put("expectedShortfallPct", pctOfEquity(expectedShortfall95, equity));
        portfolioRisk.put("riskBudget", scaleMoney(riskBudget));
        portfolioRisk.put("correlationMultiplier", roundDouble(correlationMultiplier));
        portfolioRisk.put("gateStatus", gateStatus);
        portfolioRisk.put("gateReasons", gateReasons);
        return portfolioRisk;
    }

    private static Map<String, Object> buildPreTradeGate(Map<String, Object> portfolioRisk) {
        List<String> reasons = portfolioRisk.get("gateReasons") instanceof List<?> rawReasons
                ? rawReasons.stream().map(String::valueOf).toList()
                : List.of();
        String status = stringValue(portfolioRisk.get("gateStatus"), "UNKNOWN");
        Map<String, Object> preTradeGate = new LinkedHashMap<>();
        preTradeGate.put("status", status);
        preTradeGate.put("allowed", "PASS".equals(status) || "WARN".equals(status));
        preTradeGate.put("primaryReason", reasons.isEmpty() ? "NONE" : reasons.get(0));
        preTradeGate.put("reasons", reasons);
        preTradeGate.put("evaluatedAt", DateTimeUtil.nowUtc());
        return preTradeGate;
    }

    private static double correlationMultiplier(List<String> riskFlags) {
        boolean stressed = riskFlags.stream().anyMatch(flag ->
                flag.contains("DIVERGENCE")
                        || flag.contains("MISSING_TIMEFRAMES")
                        || flag.contains("OVERBOUGHT")
                        || flag.contains("OVERSOLD"));
        return stressed ? 1.15d : 1.0d;
    }

    private static BigDecimal pctOfEquity(BigDecimal value, BigDecimal equity) {
        return value == null ? null : value.movePointRight(2).divide(equity, 4, RoundingMode.HALF_UP);
    }

    private static String stringValue(Object value, String fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value);
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private static double roundDouble(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static BigDecimal scaleMoney(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal scalePrice(BigDecimal value) {
        return value.setScale(8, RoundingMode.HALF_UP);
    }

    private record OrderMath(
            BigDecimal stopLossPrice,
            BigDecimal takeProfitPrice,
            BigDecimal positionSize,
            BigDecimal positionNotional,
            BigDecimal maxLossAmount,
            boolean cappedByMaxNotional
    ) {
        boolean hasRepresentableSize() {
            return positionSize.signum() > 0 && scaleMoney(positionNotional).signum() > 0;
        }

        static OrderMath noTrade(BigDecimal entryPrice) {
            return new OrderMath(
                    entryPrice,
                    entryPrice,
                    BigDecimal.ZERO.setScale(POSITION_SIZE_SCALE),
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    false);
        }
    }
}
