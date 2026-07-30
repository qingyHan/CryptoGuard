package com.crypto.api.service.kpi;

import com.crypto.api.dto.CognitionKpiQueryRequest;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.DecisionQualitySourceKpi;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/** 查询建议级决策质量指标，并统一处理查询范围与就绪判定。 */
@Slf4j
@Component
public class DecisionQualityKpiQuery {

    private static final long DECISION_QUALITY_MIN_SUGGESTION_COUNT = 30L;
    private static final double DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE = 0.2d;
    private static final String DECISION_QUALITY_WINDOW_ANCHOR_TRIGGER = "DECISION_TRIGGER_TS_MS";
    private static final String DECISION_QUALITY_WINDOW_ANCHOR_OUTCOME_EVALUATED = "OUTCOME_EVALUATED_AT_MS";
    private static final String SCOPE_ALL = "ALL";
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final DecisionQualityHorizonKpiQuery horizonKpiQuery;

    @Value("${cognition.kpi.decision-quality.min-horizon-sample-count:30}")
    private long minHorizonSampleCount = 30L;

    @Value("${cognition.kpi.decision-quality.assumed-round-trip-cost-bps:10.0}")
    private double assumedRoundTripCostBps = 10.0d;

    @Value("${cognition.kpi.decision-quality.max-mean-return-drift-bps:20.0}")
    private double maxMeanReturnDriftBps = 20.0d;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "JdbcTemplate 是由 Spring 管理并按设计共享的线程安全查询依赖")
    public DecisionQualityKpiQuery(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.horizonKpiQuery = new DecisionQualityHorizonKpiQuery(clickHouseJdbcTemplate);
    }

    public CognitionKpiResponse query(
            String symbol,
            CognitionKpiQueryRequest.DecisionQualityFilters filters) {
        CognitionKpiQueryRequest.DecisionQualityFilters safeFilters = filters == null
                ? CognitionKpiQueryRequest.DecisionQualityFilters.empty()
                : filters;
        return queryDecisionQualityFactKpi(decisionQualityKpiScope(
                symbol, safeFilters));
    }

    private CognitionKpiResponse queryDecisionQualityFactKpi(DecisionQualityKpiScope scope) {
        String sql = "SELECT " +
                "    count() as decision_quality_fact_count, " +
                "    countIf(has_suggestion) as decision_quality_suggestion_count, " +
                "    countIf(has_suggestion AND has_feedback) as decision_quality_feedback_linked_count, " +
                "    countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() + ") " +
                "      as decision_quality_outcome_linked_count, " +
                "    countIf(has_suggestion AND has_evidence_interaction) " +
                "      as decision_quality_evidence_linked_count, " +
                "    if(countIf(has_suggestion) = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_feedback)) / countIf(has_suggestion)) " +
                "      as decision_quality_feedback_linked_rate, " +
                "    if(countIf(has_suggestion) = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() + ")) / " +
                "      countIf(has_suggestion)) " +
                "      as decision_quality_outcome_linked_rate, " +
                "    if(countIf(has_suggestion) = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_evidence_interaction)) / countIf(has_suggestion)) " +
                "      as decision_quality_evidence_linked_rate, " +
                "    countIf(has_suggestion AND decision_source = 'MODEL_SIGNAL') " +
                "      as decision_quality_model_signal_suggestion_count, " +
                "    countIf(has_suggestion AND has_outcome AND decision_source = 'MODEL_SIGNAL'" +
                scope.outcomeFilterCondition() + ") " +
                "      as decision_quality_model_signal_outcome_linked_count, " +
                "    if(countIf(has_suggestion AND decision_source = 'MODEL_SIGNAL') = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_outcome AND decision_source = 'MODEL_SIGNAL'" +
                scope.outcomeFilterCondition() + ")) / " +
                "      countIf(has_suggestion AND decision_source = 'MODEL_SIGNAL')) " +
                "      as decision_quality_model_signal_outcome_linked_rate, " +
                "    if(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                ") = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "        AND outcome_provenance = 'SYNTHETIC')) / countIf(has_suggestion AND has_outcome" +
                scope.outcomeFilterCondition() + ")) " +
                "      as decision_quality_synthetic_outcome_rate, " +
                "    countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "      AND isNotNull(outcome_evaluated_at_ms)) " +
                "      as decision_quality_outcome_evaluated_count, " +
                "    if(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() + ") = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "        AND isNotNull(outcome_evaluated_at_ms))) / countIf(has_suggestion AND has_outcome" +
                scope.outcomeFilterCondition() + ")) " +
                "      as decision_quality_outcome_evaluation_coverage_rate, " +
                "    countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "      AND isNotNull(outcome_evaluated_at_ms) " +
                "      AND outcome_evaluated_at_ms < decision_trigger_ts_ms) " +
                "      as decision_quality_outcome_evaluation_invalid_count, " +
                "    if(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "      AND isNotNull(outcome_evaluated_at_ms)) = 0, 0.0, " +
                "      toFloat64(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "        AND isNotNull(outcome_evaluated_at_ms) " +
                "        AND outcome_evaluated_at_ms < decision_trigger_ts_ms)) / " +
                "      countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "        AND isNotNull(outcome_evaluated_at_ms))) " +
                "      as decision_quality_outcome_evaluation_invalid_rate, " +
                "    if(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "      AND isNotNull(outcome_evaluated_at_ms) " +
                "      AND outcome_evaluated_at_ms >= decision_trigger_ts_ms) = 0, 0.0, " +
                "      avgIf(outcome_evaluated_at_ms - decision_trigger_ts_ms, has_suggestion AND has_outcome" +
                scope.outcomeFilterCondition() + " AND isNotNull(outcome_evaluated_at_ms) " +
                "      AND outcome_evaluated_at_ms >= decision_trigger_ts_ms)) " +
                "      as decision_quality_avg_outcome_evaluation_lag_ms, " +
                "    if(countIf(has_suggestion AND has_outcome" + scope.outcomeFilterCondition() +
                "      AND isNotNull(outcome_evaluated_at_ms) " +
                "      AND outcome_evaluated_at_ms >= decision_trigger_ts_ms) = 0, 0, " +
                "      maxIf(outcome_evaluated_at_ms, has_suggestion AND has_outcome" +
                scope.outcomeFilterCondition() + " AND isNotNull(outcome_evaluated_at_ms) " +
                "      AND outcome_evaluated_at_ms >= decision_trigger_ts_ms)) " +
                "      as decision_quality_latest_outcome_evaluated_at_ms " +
                "  FROM ads_decision_quality_fact";
        if (!scope.filterClause().isBlank()) {
            sql = sql + " WHERE " + scope.filterClause();
        }

        try {
            CognitionKpiResponse kpi = clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    long suggestionCount = rs.getLong("decision_quality_suggestion_count");
                    long outcomeLinkedCount = rs.getLong("decision_quality_outcome_linked_count");
                    double syntheticOutcomeRate = rs.getDouble("decision_quality_synthetic_outcome_rate");
                    DecisionQualityReadiness readiness = decisionQualityReadiness(
                            suggestionCount,
                            outcomeLinkedCount,
                            syntheticOutcomeRate
                    );
                    return CognitionKpiResponse.builder()
                            .decisionQualityFactCount(rs.getLong("decision_quality_fact_count"))
                            .decisionQualitySuggestionCount(suggestionCount)
                            .decisionQualityFeedbackLinkedCount(
                                    rs.getLong("decision_quality_feedback_linked_count"))
                            .decisionQualityOutcomeLinkedCount(outcomeLinkedCount)
                            .decisionQualityEvidenceLinkedCount(
                                    rs.getLong("decision_quality_evidence_linked_count"))
                            .decisionQualityFeedbackLinkedRate(
                                    rs.getDouble("decision_quality_feedback_linked_rate"))
                            .decisionQualityOutcomeLinkedRate(
                                    rs.getDouble("decision_quality_outcome_linked_rate"))
                            .decisionQualityEvidenceLinkedRate(
                                    rs.getDouble("decision_quality_evidence_linked_rate"))
                            .decisionQualityModelSignalSuggestionCount(
                                    rs.getLong("decision_quality_model_signal_suggestion_count"))
                            .decisionQualityModelSignalOutcomeLinkedCount(
                                    rs.getLong("decision_quality_model_signal_outcome_linked_count"))
                            .decisionQualityModelSignalOutcomeLinkedRate(
                                    rs.getDouble("decision_quality_model_signal_outcome_linked_rate"))
                            .decisionQualityReadinessStatus(readiness.status())
                            .decisionQualityReadinessReason(readiness.reason())
                            .decisionQualityMinSuggestionCount(DECISION_QUALITY_MIN_SUGGESTION_COUNT)
                            .decisionQualityMaxSyntheticOutcomeRate(DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE)
                            .decisionQualitySyntheticOutcomeRate(syntheticOutcomeRate)
                            .decisionQualityOutcomeEvaluatedCount(
                                    rs.getLong("decision_quality_outcome_evaluated_count"))
                            .decisionQualityOutcomeEvaluationCoverageRate(
                                    rs.getDouble("decision_quality_outcome_evaluation_coverage_rate"))
                            .decisionQualityOutcomeEvaluationInvalidCount(
                                    rs.getLong("decision_quality_outcome_evaluation_invalid_count"))
                            .decisionQualityOutcomeEvaluationInvalidRate(
                                    rs.getDouble("decision_quality_outcome_evaluation_invalid_rate"))
                            .decisionQualityAvgOutcomeEvaluationLagMs(
                                    rs.getDouble("decision_quality_avg_outcome_evaluation_lag_ms"))
                            .decisionQualityLatestOutcomeEvaluatedAtMs(
                                    rs.getLong("decision_quality_latest_outcome_evaluated_at_ms"))
                            .decisionQualityScopeSymbol(scope.responseSymbol())
                            .decisionQualityScopeOutcomeHorizonMinutes(scope.responseOutcomeHorizonMinutes())
                            .decisionQualityScopeLookbackHours(scope.responseLookbackHours())
                            .decisionQualityScopeWindowAnchor(scope.responseWindowAnchor())
                            .decisionQualityScopeSignalSource(scope.responseSignalSource())
                            .decisionQualityScopeStrategyType(scope.responseStrategyType())
                            .decisionQualityScopeInterval(scope.responseInterval())
                            .decisionQualityScopeAccountId(scope.responseAccountId())
                            .build();
                }
                return emptyDecisionQualityFactKpi(scope);
            });
            if (kpi == null) {
                kpi = emptyDecisionQualityFactKpi(scope);
            }
            kpi.setDecisionQualitySourceBreakdown(queryDecisionQualitySourceBreakdown(scope));
            kpi.setDecisionQualityHorizonBreakdown(horizonKpiQuery.query(
                    scope.horizonDimensionFilterClause(),
                    scope.currentWindowCondition(),
                    scope.previousWindowCondition(),
                    scope.lookbackHours() != null,
                    assumedRoundTripCostBps,
                    minHorizonSampleCount,
                    maxMeanReturnDriftBps));
            return kpi;
        } catch (Exception e) {
            log.info("从 ClickHouse 查询建议级质量 fact KPI 失败，保留其他 KPI 并将 fact 指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyDecisionQualityFactKpi(scope);
        }
    }

    private List<DecisionQualitySourceKpi> queryDecisionQualitySourceBreakdown(DecisionQualityKpiScope scope) {
        String currentWindowCondition = scope.currentWindowCondition();
        String previousWindowCondition = scope.previousWindowCondition();
        String currentSuggestionCondition = "has_suggestion AND " + currentWindowCondition;
        String currentFeedbackCondition = "has_suggestion AND has_feedback AND " + currentWindowCondition;
        String currentOutcomeCondition = "has_suggestion AND has_outcome"
                + scope.outcomeFilterCondition() + " AND " + currentWindowCondition;
        String currentEvidenceCondition = "has_suggestion AND has_evidence_interaction AND "
                + currentWindowCondition;
        String previousSuggestionCondition = "has_suggestion AND " + previousWindowCondition;
        String previousOutcomeCondition = "has_suggestion AND has_outcome"
                + scope.outcomeFilterCondition() + " AND " + previousWindowCondition;
        String currentOutcomeLinkedRate = "if(countIf(" + currentSuggestionCondition + ") = 0, 0.0, "
                + "toFloat64(countIf(" + currentOutcomeCondition + ")) / countIf("
                + currentSuggestionCondition + "))";
        String previousOutcomeLinkedRate = "if(countIf(" + previousSuggestionCondition + ") = 0, 0.0, "
                + "toFloat64(countIf(" + previousOutcomeCondition + ")) / countIf("
                + previousSuggestionCondition + "))";
        String currentOutcomeHitRate = "if(countIf(" + currentOutcomeCondition + ") = 0, 0.0, "
                + "toFloat64(countIf(" + currentOutcomeCondition + " AND outcome_label = 'HIT')) / countIf("
                + currentOutcomeCondition + "))";
        String previousOutcomeHitRate = "if(countIf(" + previousOutcomeCondition + ") = 0, 0.0, "
                + "toFloat64(countIf(" + previousOutcomeCondition + " AND outcome_label = 'HIT')) / countIf("
                + previousOutcomeCondition + "))";
        String currentAvgOutcomeAlignedReturnBps = "if(countIf(" + currentOutcomeCondition
                + " AND isNotNull(outcome_aligned_return_bps)) = 0, 0.0, "
                + "avgIf(outcome_aligned_return_bps, " + currentOutcomeCondition
                + " AND isNotNull(outcome_aligned_return_bps)))";
        String previousAvgOutcomeAlignedReturnBps = "if(countIf(" + previousOutcomeCondition
                + " AND isNotNull(outcome_aligned_return_bps)) = 0, 0.0, "
                + "avgIf(outcome_aligned_return_bps, " + previousOutcomeCondition
                + " AND isNotNull(outcome_aligned_return_bps)))";
        String currentAvgOutcomeMaeBps = "if(countIf(" + currentOutcomeCondition
                + " AND isNotNull(outcome_max_adverse_excursion_bps)) = 0, 0.0, "
                + "avgIf(outcome_max_adverse_excursion_bps, " + currentOutcomeCondition
                + " AND isNotNull(outcome_max_adverse_excursion_bps)))";
        String previousAvgOutcomeMaeBps = "if(countIf(" + previousOutcomeCondition
                + " AND isNotNull(outcome_max_adverse_excursion_bps)) = 0, 0.0, "
                + "avgIf(outcome_max_adverse_excursion_bps, " + previousOutcomeCondition
                + " AND isNotNull(outcome_max_adverse_excursion_bps)))";
        String sql = "SELECT " +
                "    decision_source, " +
                "    countIf(" + currentSuggestionCondition + ") as suggestion_count, " +
                "    countIf(" + currentFeedbackCondition + ") as feedback_linked_count, " +
                "    countIf(" + currentOutcomeCondition + ") as outcome_linked_count, " +
                "    countIf(" + currentEvidenceCondition + ") as evidence_linked_count, " +
                "    if(countIf(" + currentSuggestionCondition + ") = 0, 0.0, " +
                "      toFloat64(countIf(" + currentFeedbackCondition + ")) / countIf(" +
                currentSuggestionCondition + ")) " +
                "      as feedback_linked_rate, " +
                "    " + currentOutcomeLinkedRate + " " +
                "      as outcome_linked_rate, " +
                "    if(countIf(" + currentSuggestionCondition + ") = 0, 0.0, " +
                "      toFloat64(countIf(" + currentEvidenceCondition + ")) / countIf(" +
                currentSuggestionCondition + ")) " +
                "      as evidence_linked_rate, " +
                "    countIf(" + previousSuggestionCondition + ") as previous_suggestion_count, " +
                "    countIf(" + previousOutcomeCondition + ") as previous_outcome_linked_count, " +
                "    " + previousOutcomeLinkedRate + " as previous_outcome_linked_rate, " +
                "    (" + currentOutcomeLinkedRate + ") - (" + previousOutcomeLinkedRate + ") " +
                "      as outcome_linked_rate_delta, " +
                "    " + currentOutcomeHitRate + " as outcome_hit_rate, " +
                "    " + previousOutcomeHitRate + " as previous_outcome_hit_rate, " +
                "    (" + currentOutcomeHitRate + ") - (" + previousOutcomeHitRate + ") " +
                "      as outcome_hit_rate_delta, " +
                "    " + currentAvgOutcomeAlignedReturnBps + " " +
                "      as avg_outcome_aligned_return_bps, " +
                "    " + previousAvgOutcomeAlignedReturnBps + " " +
                "      as previous_avg_outcome_aligned_return_bps, " +
                "    (" + currentAvgOutcomeAlignedReturnBps + ") - (" + previousAvgOutcomeAlignedReturnBps + ") " +
                "      as avg_outcome_aligned_return_bps_delta, " +
                "    " + currentAvgOutcomeMaeBps + " " +
                "      as avg_outcome_mae_bps, " +
                "    " + previousAvgOutcomeMaeBps + " " +
                "      as previous_avg_outcome_mae_bps, " +
                "    (" + currentAvgOutcomeMaeBps + ") - (" + previousAvgOutcomeMaeBps + ") " +
                "      as avg_outcome_mae_bps_delta, " +
                "    countIf(" + currentOutcomeCondition +
                " AND isNotNull(outcome_aligned_return_bps)) " +
                "      as outcome_return_sample_count, " +
                "    countIf(" + currentOutcomeCondition +
                " AND isNotNull(outcome_max_adverse_excursion_bps)) " +
                "      as outcome_mae_sample_count, " +
                "    countIf(" + previousOutcomeCondition +
                " AND isNotNull(outcome_aligned_return_bps)) " +
                "      as previous_outcome_return_sample_count, " +
                "    countIf(" + previousOutcomeCondition +
                " AND isNotNull(outcome_max_adverse_excursion_bps)) " +
                "      as previous_outcome_mae_sample_count, " +
                "    if(countIf(" + currentOutcomeCondition +
                " AND isNotNull(outcome_aligned_return_bps)) = 0, 0.0, " +
                "      quantileExactIf(0.1)(outcome_aligned_return_bps, " +
                "        " + currentOutcomeCondition +
                " AND isNotNull(outcome_aligned_return_bps))) " +
                "      as p10_outcome_aligned_return_bps, " +
                "    if(countIf(" + currentOutcomeCondition +
                " AND isNotNull(outcome_aligned_return_bps)) = 0, 0.0, " +
                "      quantileExactIf(0.5)(outcome_aligned_return_bps, " +
                "        " + currentOutcomeCondition +
                " AND isNotNull(outcome_aligned_return_bps))) " +
                "      as p50_outcome_aligned_return_bps, " +
                "    if(countIf(" + currentOutcomeCondition +
                " AND isNotNull(outcome_max_adverse_excursion_bps)) = 0, 0.0, " +
                "      quantileExactIf(0.95)(outcome_max_adverse_excursion_bps, " +
                "        " + currentOutcomeCondition +
                " AND isNotNull(outcome_max_adverse_excursion_bps))) " +
                "      as p95_outcome_mae_bps, " +
                "    countIf(" + currentOutcomeCondition +
                " AND outcome_provenance = 'OBSERVED') " +
                "      as observed_outcome_count, " +
                "    countIf(" + currentOutcomeCondition +
                " AND outcome_provenance = 'DERIVED') " +
                "      as derived_outcome_count, " +
                "    countIf(" + currentOutcomeCondition +
                " AND outcome_provenance = 'SYNTHETIC') " +
                "      as synthetic_outcome_count, " +
                "    if(countIf(" + currentOutcomeCondition + ") = 0, 0.0, " +
                "      toFloat64(countIf(" + currentOutcomeCondition +
                "        AND outcome_provenance = 'SYNTHETIC')) / countIf(" +
                currentOutcomeCondition + ")) " +
                "      as synthetic_outcome_rate, " +
                "    multiIf( " +
                "      countIf(" + currentSuggestionCondition + ") < " + DECISION_QUALITY_MIN_SUGGESTION_COUNT + ", " +
                "        'INSUFFICIENT_SAMPLE', " +
                "      countIf(" + currentOutcomeCondition + ") = 0, " +
                "        'NO_OUTCOME', " +
                "      if(countIf(" + currentOutcomeCondition + ") = 0, 0.0, " +
                "        toFloat64(countIf(" + currentOutcomeCondition +
                "          AND outcome_provenance = 'SYNTHETIC')) / countIf(" +
                currentOutcomeCondition + ")) > " + DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE + ", " +
                "        'HIGH_SYNTHETIC', " +
                "      'READY') as readiness_status, " +
                "    multiIf( " +
                "      countIf(" + currentSuggestionCondition + ") < " + DECISION_QUALITY_MIN_SUGGESTION_COUNT + ", " +
                "        'suggestion_sample_below_minimum', " +
                "      countIf(" + currentOutcomeCondition + ") = 0, " +
                "        'outcome_sample_missing', " +
                "      if(countIf(" + currentOutcomeCondition + ") = 0, 0.0, " +
                "        toFloat64(countIf(" + currentOutcomeCondition +
                "          AND outcome_provenance = 'SYNTHETIC')) / countIf(" +
                currentOutcomeCondition + ")) > " + DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE + ", " +
                "        'synthetic_outcome_rate_above_threshold', " +
                "      'ready_for_review') as readiness_reason, " +
                "    " + DECISION_QUALITY_MIN_SUGGESTION_COUNT + " as min_suggestion_count, " +
                "    " + DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE + " as max_synthetic_outcome_rate " +
                "  FROM ads_decision_quality_fact ";
        if (!scope.sourceBreakdownFilterClause().isBlank()) {
            sql = sql + " WHERE " + scope.sourceBreakdownFilterClause();
        }
        sql = sql +
                " GROUP BY decision_source " +
                " ORDER BY suggestion_count DESC, decision_source ASC";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                List<DecisionQualitySourceKpi> rows = new java.util.ArrayList<>();
                while (rs.next()) {
                    rows.add(DecisionQualitySourceKpi.builder()
                            .decisionSource(rs.getString("decision_source"))
                            .suggestionCount(rs.getLong("suggestion_count"))
                            .feedbackLinkedCount(rs.getLong("feedback_linked_count"))
                            .outcomeLinkedCount(rs.getLong("outcome_linked_count"))
                            .evidenceLinkedCount(rs.getLong("evidence_linked_count"))
                            .feedbackLinkedRate(rs.getDouble("feedback_linked_rate"))
                            .outcomeLinkedRate(rs.getDouble("outcome_linked_rate"))
                            .evidenceLinkedRate(rs.getDouble("evidence_linked_rate"))
                            .previousSuggestionCount(rs.getLong("previous_suggestion_count"))
                            .previousOutcomeLinkedCount(rs.getLong("previous_outcome_linked_count"))
                            .previousOutcomeLinkedRate(rs.getDouble("previous_outcome_linked_rate"))
                            .outcomeLinkedRateDelta(rs.getDouble("outcome_linked_rate_delta"))
                            .previousOutcomeHitRate(rs.getDouble("previous_outcome_hit_rate"))
                            .outcomeHitRateDelta(rs.getDouble("outcome_hit_rate_delta"))
                            .previousAvgOutcomeAlignedReturnBps(
                                    rs.getDouble("previous_avg_outcome_aligned_return_bps"))
                            .avgOutcomeAlignedReturnBpsDelta(
                                    rs.getDouble("avg_outcome_aligned_return_bps_delta"))
                            .previousAvgOutcomeMaeBps(rs.getDouble("previous_avg_outcome_mae_bps"))
                            .avgOutcomeMaeBpsDelta(rs.getDouble("avg_outcome_mae_bps_delta"))
                            .previousOutcomeReturnSampleCount(
                                    rs.getLong("previous_outcome_return_sample_count"))
                            .previousOutcomeMaeSampleCount(rs.getLong("previous_outcome_mae_sample_count"))
                            .outcomeHitRate(rs.getDouble("outcome_hit_rate"))
                            .avgOutcomeAlignedReturnBps(
                                    rs.getDouble("avg_outcome_aligned_return_bps"))
                            .avgOutcomeMaeBps(rs.getDouble("avg_outcome_mae_bps"))
                            .outcomeReturnSampleCount(rs.getLong("outcome_return_sample_count"))
                            .outcomeMaeSampleCount(rs.getLong("outcome_mae_sample_count"))
                            .p10OutcomeAlignedReturnBps(
                                    rs.getDouble("p10_outcome_aligned_return_bps"))
                            .p50OutcomeAlignedReturnBps(
                                    rs.getDouble("p50_outcome_aligned_return_bps"))
                            .p95OutcomeMaeBps(rs.getDouble("p95_outcome_mae_bps"))
                            .observedOutcomeCount(rs.getLong("observed_outcome_count"))
                            .derivedOutcomeCount(rs.getLong("derived_outcome_count"))
                            .syntheticOutcomeCount(rs.getLong("synthetic_outcome_count"))
                            .syntheticOutcomeRate(rs.getDouble("synthetic_outcome_rate"))
                            .readinessStatus(rs.getString("readiness_status"))
                            .readinessReason(rs.getString("readiness_reason"))
                            .minSuggestionCount(rs.getLong("min_suggestion_count"))
                            .maxSyntheticOutcomeRate(rs.getDouble("max_synthetic_outcome_rate"))
                            .build());
                }
                return List.copyOf(rows);
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询建议级质量来源分层失败，保留总闭合率并将来源分层降级为空: reason={}",
                    exceptionType(e));
            return List.of();
        }
    }

    private CognitionKpiResponse emptyDecisionQualityFactKpi(DecisionQualityKpiScope scope) {
        return CognitionKpiResponse.builder()
                .decisionQualityFactCount(0)
                .decisionQualitySuggestionCount(0)
                .decisionQualityFeedbackLinkedCount(0)
                .decisionQualityOutcomeLinkedCount(0)
                .decisionQualityEvidenceLinkedCount(0)
                .decisionQualityFeedbackLinkedRate(0.0)
                .decisionQualityOutcomeLinkedRate(0.0)
                .decisionQualityEvidenceLinkedRate(0.0)
                .decisionQualityModelSignalSuggestionCount(0)
                .decisionQualityModelSignalOutcomeLinkedCount(0)
                .decisionQualityModelSignalOutcomeLinkedRate(0.0)
                .decisionQualityReadinessStatus("INSUFFICIENT_SAMPLE")
                .decisionQualityReadinessReason("suggestion_sample_below_minimum")
                .decisionQualityMinSuggestionCount(DECISION_QUALITY_MIN_SUGGESTION_COUNT)
                .decisionQualityMaxSyntheticOutcomeRate(DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE)
                .decisionQualitySyntheticOutcomeRate(0.0)
                .decisionQualityOutcomeEvaluatedCount(0)
                .decisionQualityOutcomeEvaluationCoverageRate(0.0)
                .decisionQualityOutcomeEvaluationInvalidCount(0)
                .decisionQualityOutcomeEvaluationInvalidRate(0.0)
                .decisionQualityAvgOutcomeEvaluationLagMs(0.0)
                .decisionQualityLatestOutcomeEvaluatedAtMs(0)
                .decisionQualityScopeSymbol(scope.responseSymbol())
                .decisionQualityScopeOutcomeHorizonMinutes(scope.responseOutcomeHorizonMinutes())
                .decisionQualityScopeLookbackHours(scope.responseLookbackHours())
                .decisionQualityScopeWindowAnchor(scope.responseWindowAnchor())
                .decisionQualityScopeSignalSource(scope.responseSignalSource())
                .decisionQualityScopeStrategyType(scope.responseStrategyType())
                .decisionQualityScopeInterval(scope.responseInterval())
                .decisionQualityScopeAccountId(scope.responseAccountId())
                .decisionQualitySourceBreakdown(List.of())
                .decisionQualityHorizonBreakdown(List.of())
                .build();
    }

    private DecisionQualityKpiScope decisionQualityKpiScope(
            String symbol,
            CognitionKpiQueryRequest.DecisionQualityFilters filters
    ) {
        return new DecisionQualityKpiScope(
                normalizeKpiSymbol(symbol),
                normalizeDecisionQualityOutcomeHorizonMinutes(filters.outcomeHorizonMinutes()),
                normalizeDecisionQualityLookbackHours(filters.lookbackHours()),
                normalizeDecisionQualityWindowAnchor(filters.windowAnchor()),
                normalizeDecisionQualityDimension(filters.signalSource(), 80),
                normalizeDecisionQualityDimension(filters.strategyType(), 80),
                normalizeDecisionQualityDimension(filters.interval(), 20),
                normalizeDecisionQualityDimension(filters.accountId(), 80)
        );
    }

    private String normalizeKpiSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        String normalized = symbol.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z0-9._:-]{1,40}") ? normalized : null;
    }

    private Integer normalizeDecisionQualityOutcomeHorizonMinutes(String horizonMinutes) {
        if (horizonMinutes == null || horizonMinutes.isBlank()) {
            return null;
        }
        String normalized = horizonMinutes.trim();
        if (!normalized.matches("[0-9]{1,5}")) {
            return null;
        }
        int parsed = Integer.parseInt(normalized);
        return parsed > 0 && parsed <= 10080 ? parsed : null;
    }

    private Integer normalizeDecisionQualityLookbackHours(String lookbackHours) {
        if (lookbackHours == null || lookbackHours.isBlank()) {
            return null;
        }
        String normalized = lookbackHours.trim();
        if (!normalized.matches("[0-9]{1,4}")) {
            return null;
        }
        int parsed = Integer.parseInt(normalized);
        return parsed > 0 && parsed <= 8760 ? parsed : null;
    }

    private String normalizeDecisionQualityWindowAnchor(String windowAnchor) {
        if (windowAnchor == null || windowAnchor.isBlank()) {
            return DECISION_QUALITY_WINDOW_ANCHOR_TRIGGER;
        }
        String normalized = windowAnchor.trim().toUpperCase(Locale.ROOT);
        if (DECISION_QUALITY_WINDOW_ANCHOR_OUTCOME_EVALUATED.equals(normalized)) {
            return DECISION_QUALITY_WINDOW_ANCHOR_OUTCOME_EVALUATED;
        }
        return DECISION_QUALITY_WINDOW_ANCHOR_TRIGGER;
    }

    private String normalizeDecisionQualityDimension(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        return normalized.length() <= maxLength && normalized.matches("[A-Za-z0-9._:-]+")
                ? normalized
                : null;
    }

    private DecisionQualityReadiness decisionQualityReadiness(
            long suggestionCount,
            long outcomeLinkedCount,
            double syntheticOutcomeRate
    ) {
        if (suggestionCount < DECISION_QUALITY_MIN_SUGGESTION_COUNT) {
            return new DecisionQualityReadiness("INSUFFICIENT_SAMPLE", "suggestion_sample_below_minimum");
        }
        if (outcomeLinkedCount <= 0) {
            return new DecisionQualityReadiness("NO_OUTCOME", "outcome_sample_missing");
        }
        if (syntheticOutcomeRate > DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE) {
            return new DecisionQualityReadiness("HIGH_SYNTHETIC", "synthetic_outcome_rate_above_threshold");
        }
        return new DecisionQualityReadiness("READY", "ready_for_review");
    }

    private record DecisionQualityKpiScope(
            String symbol,
            Integer outcomeHorizonMinutes,
            Integer lookbackHours,
            String windowAnchor,
            String signalSource,
            String strategyType,
            String interval,
            String accountId
    ) {
        String filterClause() {
            List<String> filters = dimensionFilters();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (lookbackHours != null) {
                filters.add(currentWindowCondition());
            }
            return String.join(" AND ", filters);
        }

        String outcomeFilterCondition() {
            return outcomeHorizonMinutes == null ? "" : " AND outcome_horizon_minutes = " + outcomeHorizonMinutes;
        }

        String currentWindowCondition() {
            if (lookbackHours == null) {
                return "1 = 1";
            }
            if (DECISION_QUALITY_WINDOW_ANCHOR_OUTCOME_EVALUATED.equals(windowAnchor)) {
                return "isNotNull(outcome_evaluated_at_ms) "
                        + "AND outcome_evaluated_at_ms >= toUnixTimestamp64Milli(now64(3)) - "
                        + lookbackHours + " * 3600000";
            }
            return "decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - "
                    + lookbackHours + " * 3600000";
        }

        String previousWindowCondition() {
            if (lookbackHours == null) {
                return "0 = 1";
            }
            int previousLookbackHours = lookbackHours * 2;
            if (DECISION_QUALITY_WINDOW_ANCHOR_OUTCOME_EVALUATED.equals(windowAnchor)) {
                return "isNotNull(outcome_evaluated_at_ms) "
                        + "AND outcome_evaluated_at_ms >= toUnixTimestamp64Milli(now64(3)) - "
                        + previousLookbackHours + " * 3600000"
                        + " AND outcome_evaluated_at_ms < toUnixTimestamp64Milli(now64(3)) - "
                        + lookbackHours + " * 3600000";
            }
            return "decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - "
                    + previousLookbackHours + " * 3600000"
                    + " AND decision_trigger_ts_ms < toUnixTimestamp64Milli(now64(3)) - "
                    + lookbackHours + " * 3600000";
        }

        String sourceBreakdownFilterClause() {
            List<String> filters = dimensionFilters();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (lookbackHours != null) {
                filters.add("((" + currentWindowCondition() + ") OR (" + previousWindowCondition() + "))");
            }
            return String.join(" AND ", filters);
        }

        String horizonDimensionFilterClause() {
            List<String> filters = dimensionFilters();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (outcomeHorizonMinutes != null) {
                filters.add("outcome_horizon_minutes = " + outcomeHorizonMinutes);
            }
            return String.join(" AND ", filters);
        }

        private List<String> dimensionFilters() {
            List<String> filters = new java.util.ArrayList<>();
            addCaseInsensitiveFilter(filters, "signal_source", signalSource);
            addCaseInsensitiveFilter(filters, "strategy_type", strategyType);
            addCaseInsensitiveFilter(filters, "timeframe", interval);
            addCaseInsensitiveFilter(filters, "account_id", accountId);
            return filters;
        }

        private static void addCaseInsensitiveFilter(List<String> filters, String column, String value) {
            if (value != null) {
                filters.add("lowerUTF8(" + column + ") = lowerUTF8('" + value + "')");
            }
        }

        String responseSymbol() {
            return symbol == null ? SCOPE_ALL : symbol;
        }

        String responseOutcomeHorizonMinutes() {
            return outcomeHorizonMinutes == null ? SCOPE_ALL : String.valueOf(outcomeHorizonMinutes);
        }

        String responseLookbackHours() {
            return lookbackHours == null ? SCOPE_ALL : String.valueOf(lookbackHours);
        }

        String responseWindowAnchor() {
            return windowAnchor;
        }

        String responseSignalSource() {
            return signalSource == null ? SCOPE_ALL : signalSource;
        }

        String responseStrategyType() {
            return strategyType == null ? SCOPE_ALL : strategyType;
        }

        String responseInterval() {
            return interval == null ? SCOPE_ALL : interval;
        }

        String responseAccountId() {
            return accountId == null ? SCOPE_ALL : accountId;
        }
    }

    private record DecisionQualityReadiness(String status, String reason) {
    }


    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
