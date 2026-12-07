package com.crypto.api.service.risk;

import java.math.BigDecimal;

/** 单次实时风控决策使用的仓位与敞口参数。 */
public record RiskExecutionPolicy(
        BigDecimal accountEquity,
        double riskPct,
        BigDecimal exposureWarnPct,
        BigDecimal exposureLimitPct) {

    static final BigDecimal MIN_RISK_PCT = new BigDecimal("0.1");
    static final BigDecimal MAX_RISK_PCT = new BigDecimal("5.0");

    public RiskExecutionPolicy {
        if (accountEquity == null || accountEquity.signum() <= 0
                || !Double.isFinite(riskPct) || riskPct < MIN_RISK_PCT.doubleValue()
                || riskPct > MAX_RISK_PCT.doubleValue()
                || !validExposureThresholds(exposureWarnPct, exposureLimitPct)) {
            throw new IllegalArgumentException("Invalid realtime risk policy");
        }
    }

    static boolean validExposureThresholds(BigDecimal warnPct, BigDecimal limitPct) {
        return warnPct != null && warnPct.signum() >= 0
                && limitPct != null && limitPct.signum() > 0
                && warnPct.compareTo(limitPct) <= 0;
    }
}
