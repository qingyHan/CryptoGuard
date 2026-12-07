package com.crypto.api.service.kpi;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.cognition.logging.DecisionQualityHorizonKpi;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 查询固定 outcome 窗口质量分布，并在应用层计算置信区间与漂移状态。 */
final class DecisionQualityHorizonKpiQuery {

    private static final double Z_95 = 1.959963984540054d;
    private final JdbcTemplate clickHouseJdbcTemplate;

    DecisionQualityHorizonKpiQuery(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    List<DecisionQualityHorizonKpi> query(
            long tenantId,
            String dimensionFilterClause,
            String currentWindowCondition,
            String previousWindowCondition,
            boolean previousWindowEnabled,
            double assumedRoundTripCostBps,
            long minSampleCount,
            double maxMeanReturnDriftBps) {
        double safeCostBps = clampFinite(assumedRoundTripCostBps, 0.0d, 1_000.0d, 10.0d);
        long safeMinSampleCount = Math.max(2L, minSampleCount);
        double safeDriftBps = clampFinite(maxMeanReturnDriftBps, 0.0d, 100_000.0d, 20.0d);
        String costLiteral = String.format(Locale.ROOT, "%.6f", safeCostBps);
        String currentEligible = eligibleCondition(currentWindowCondition);
        String previousEligible = eligibleCondition(previousWindowCondition);
        String currentNetReturn = netReturnExpression(costLiteral);
        String previousNetReturn = netReturnExpression(costLiteral);
        String buyHoldNetReturnExpression = "outcome_return_bps - " + costLiteral;

        String sql = "SELECT "
                + "decision_source, outcome_horizon_minutes, "
                + "countIf(" + currentEligible + ") AS sample_count, "
                + "countIf(" + currentEligible + " AND outcome_label = 'HIT') AS hit_count, "
                + "if(countIf(" + currentEligible + ") = 0, 0.0, "
                + "toFloat64(countIf(" + currentEligible + " AND outcome_label = 'HIT')) / "
                + "countIf(" + currentEligible + ")) AS hit_rate, "
                + "if(countIf(" + currentEligible + ") = 0, 0.0, avgIf(outcome_aligned_return_bps, "
                + currentEligible + ")) AS avg_gross_aligned_return_bps, "
                + "if(countIf(" + currentEligible + ") = 0, 0.0, avgIf(" + currentNetReturn + ", "
                + currentEligible + ")) AS avg_net_aligned_return_bps, "
                + "if(countIf(" + currentEligible + ") = 0, 0.0, avgIf(" + buyHoldNetReturnExpression + ", "
                + currentEligible + ")) AS avg_buy_hold_net_return_bps, "
                + "if(countIf(" + currentEligible + ") < 2, 0.0, stddevSampIf(" + currentNetReturn + ", "
                + currentEligible + ")) AS net_return_stddev_bps, "
                + quantileExpression("0.1", currentNetReturn, currentEligible, "p10_net_return_bps")
                + quantileExpression("0.5", currentNetReturn, currentEligible, "p50_net_return_bps")
                + quantileExpression("0.9", currentNetReturn, currentEligible, "p90_net_return_bps")
                + "if(countIf(" + currentEligible
                + " AND isNotNull(outcome_max_adverse_excursion_bps)) = 0, 0.0, "
                + "avgIf(outcome_max_adverse_excursion_bps, " + currentEligible
                + " AND isNotNull(outcome_max_adverse_excursion_bps))) AS avg_mae_bps, "
                + "if(countIf(" + currentEligible
                + " AND isNotNull(outcome_max_adverse_excursion_bps)) = 0, 0.0, "
                + "quantileExactIf(0.95)(outcome_max_adverse_excursion_bps, " + currentEligible
                + " AND isNotNull(outcome_max_adverse_excursion_bps))) AS p95_mae_bps, "
                + "countIf((" + currentWindowCondition + ") AND outcome_provenance = 'SYNTHETIC') "
                + "AS excluded_synthetic_count, "
                + "countIf(" + previousEligible + ") AS previous_sample_count, "
                + "if(countIf(" + previousEligible + ") = 0, 0.0, avgIf(" + previousNetReturn + ", "
                + previousEligible + ")) AS previous_avg_net_aligned_return_bps "
                + "FROM ads_decision_quality_horizon_fact WHERE tenant_id IN (?, 0)"
                + (dimensionFilterClause == null || dimensionFilterClause.isBlank()
                ? "" : " AND " + dimensionFilterClause)
                + " GROUP BY decision_source, outcome_horizon_minutes"
                + " ORDER BY decision_source ASC, outcome_horizon_minutes ASC";
        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                List<DecisionQualityHorizonKpi> rows = new ArrayList<>();
                while (rs.next()) {
                    long sampleCount = rs.getLong("sample_count");
                    long hitCount = rs.getLong("hit_count");
                    double hitRate = finiteOrZero(rs.getDouble("hit_rate"));
                    double meanNetReturn = finiteOrZero(rs.getDouble("avg_net_aligned_return_bps"));
                    double stddev = finiteOrZero(rs.getDouble("net_return_stddev_bps"));
                    double buyHoldNetReturn = finiteOrZero(rs.getDouble("avg_buy_hold_net_return_bps"));
                    long previousSampleCount = rs.getLong("previous_sample_count");
                    double previousMeanNetReturn = finiteOrZero(
                            rs.getDouble("previous_avg_net_aligned_return_bps"));
                    double[] hitRateCi = wilsonInterval(hitCount, sampleCount);
                    double[] meanReturnCi = meanConfidenceInterval(meanNetReturn, stddev, sampleCount);
                    StatisticalStatus statisticalStatus = statisticalStatus(sampleCount, safeMinSampleCount);
                    DriftStatus driftStatus = driftStatus(
                            previousWindowEnabled,
                            sampleCount,
                            previousSampleCount,
                            meanNetReturn,
                            previousMeanNetReturn,
                            safeMinSampleCount,
                            safeDriftBps);
                    rows.add(DecisionQualityHorizonKpi.builder()
                            .decisionSource(rs.getString("decision_source"))
                            .outcomeHorizonMinutes(rs.getInt("outcome_horizon_minutes"))
                            .sampleCount(sampleCount)
                            .hitCount(hitCount)
                            .hitRate(hitRate)
                            .hitRateCiLower(hitRateCi[0])
                            .hitRateCiUpper(hitRateCi[1])
                            .avgGrossAlignedReturnBps(finiteOrZero(
                                    rs.getDouble("avg_gross_aligned_return_bps")))
                            .avgNetAlignedReturnBps(meanNetReturn)
                            .avgBuyHoldNetReturnBps(buyHoldNetReturn)
                            .excessNetReturnVsBuyHoldBps(meanNetReturn - buyHoldNetReturn)
                            .netReturnStddevBps(stddev)
                            .meanNetReturnCiLowerBps(meanReturnCi[0])
                            .meanNetReturnCiUpperBps(meanReturnCi[1])
                            .p10NetReturnBps(finiteOrZero(rs.getDouble("p10_net_return_bps")))
                            .p50NetReturnBps(finiteOrZero(rs.getDouble("p50_net_return_bps")))
                            .p90NetReturnBps(finiteOrZero(rs.getDouble("p90_net_return_bps")))
                            .avgMaeBps(finiteOrZero(rs.getDouble("avg_mae_bps")))
                            .p95MaeBps(finiteOrZero(rs.getDouble("p95_mae_bps")))
                            .excludedSyntheticCount(rs.getLong("excluded_synthetic_count"))
                            .previousSampleCount(previousSampleCount)
                            .previousAvgNetAlignedReturnBps(previousMeanNetReturn)
                            .avgNetReturnDriftBps(meanNetReturn - previousMeanNetReturn)
                            .driftStatus(driftStatus.status())
                            .driftReason(driftStatus.reason())
                            .statisticalStatus(statisticalStatus.status())
                            .statisticalReason(statisticalStatus.reason())
                            .minSampleCount(safeMinSampleCount)
                            .assumedRoundTripCostBps(safeCostBps)
                            .maxMeanReturnDriftBps(safeDriftBps)
                            .build());
                }
                return List.copyOf(rows);
            }, tenantId);
        } catch (RuntimeException failure) {
            throw new ClickHouseQueryException("queryDecisionQualityHorizonKpi", failure);
        }
    }

    private static String eligibleCondition(String windowCondition) {
        return "(" + windowCondition + ")"
                + " AND outcome_provenance != 'SYNTHETIC'"
                + " AND isNotNull(outcome_return_bps)"
                + " AND isNotNull(outcome_aligned_return_bps)";
    }

    private static String netReturnExpression(String costLiteral) {
        return "outcome_aligned_return_bps - if(signal = 'HOLD', 0.0, " + costLiteral + ")";
    }

    private static String quantileExpression(
            String quantile,
            String valueExpression,
            String condition,
            String alias) {
        String prefix = "if(countIf(" + condition + ") = 0, 0.0, quantileExactIf(" + quantile + ")(";
        return prefix + valueExpression + ", " + condition + ")) AS " + alias + ", ";
    }

    static double[] wilsonInterval(long hitCount, long sampleCount) {
        if (sampleCount <= 0L) {
            return new double[]{0.0d, 0.0d};
        }
        double n = sampleCount;
        double p = Math.max(0.0d, Math.min(1.0d, (double) hitCount / n));
        double zSquared = Z_95 * Z_95;
        double denominator = 1.0d + zSquared / n;
        double center = (p + zSquared / (2.0d * n)) / denominator;
        double margin = Z_95 * Math.sqrt((p * (1.0d - p) / n) + zSquared / (4.0d * n * n))
                / denominator;
        return new double[]{Math.max(0.0d, center - margin), Math.min(1.0d, center + margin)};
    }

    static double[] meanConfidenceInterval(double mean, double sampleStddev, long sampleCount) {
        double safeMean = finiteOrZero(mean);
        if (sampleCount < 2L || !Double.isFinite(sampleStddev) || sampleStddev < 0.0d) {
            return new double[]{safeMean, safeMean};
        }
        double margin = Z_95 * sampleStddev / Math.sqrt(sampleCount);
        return new double[]{safeMean - margin, safeMean + margin};
    }

    private static StatisticalStatus statisticalStatus(long sampleCount, long minSampleCount) {
        if (sampleCount <= 0L) {
            return new StatisticalStatus("NO_ELIGIBLE_OUTCOME", "eligible_outcome_missing");
        }
        if (sampleCount < minSampleCount) {
            return new StatisticalStatus("INSUFFICIENT_SAMPLE", "eligible_sample_below_minimum");
        }
        return new StatisticalStatus("READY", "ready_for_statistical_review");
    }

    private static DriftStatus driftStatus(
            boolean previousWindowEnabled,
            long currentSampleCount,
            long previousSampleCount,
            double currentMean,
            double previousMean,
            long minSampleCount,
            double maxDriftBps) {
        if (!previousWindowEnabled) {
            return new DriftStatus("NOT_EVALUATED", "lookback_window_not_configured");
        }
        if (currentSampleCount < minSampleCount || previousSampleCount < minSampleCount) {
            return new DriftStatus("NOT_EVALUATED", "paired_window_sample_below_minimum");
        }
        if (Math.abs(currentMean - previousMean) > maxDriftBps) {
            return new DriftStatus("WARNING", "mean_net_return_drift_above_threshold");
        }
        return new DriftStatus("STABLE", "mean_net_return_drift_within_threshold");
    }

    private static double clampFinite(double value, double min, double max, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static double finiteOrZero(double value) {
        return Double.isFinite(value) ? value : 0.0d;
    }

    private record StatisticalStatus(String status, String reason) {
    }

    private record DriftStatus(String status, String reason) {
    }
}
