package com.crypto.api.service;

import com.crypto.api.service.kpi.AgentExperienceKpiQuery;
import com.crypto.api.service.kpi.DecisionQualityKpiQuery;
import com.crypto.api.service.kpi.FeedbackKpiQuery;
import com.crypto.api.service.kpi.PaperTradingKpiQuery;
import com.crypto.cognition.logging.CognitionKpiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 组合各指标族查询结果，不持有 SQL、数据库访问或指标口径规则。
 */
@Slf4j
@Service
public class CognitionKpiQueryService {

    private final FeedbackKpiQuery feedbackKpiQuery;
    private final AgentExperienceKpiQuery agentExperienceKpiQuery;
    private final DecisionQualityKpiQuery decisionQualityKpiQuery;
    private final PaperTradingKpiQuery paperTradingKpiQuery;

    public CognitionKpiQueryService(
            FeedbackKpiQuery feedbackKpiQuery,
            AgentExperienceKpiQuery agentExperienceKpiQuery,
            DecisionQualityKpiQuery decisionQualityKpiQuery,
            PaperTradingKpiQuery paperTradingKpiQuery) {
        this.feedbackKpiQuery = feedbackKpiQuery;
        this.agentExperienceKpiQuery = agentExperienceKpiQuery;
        this.decisionQualityKpiQuery = decisionQualityKpiQuery;
        this.paperTradingKpiQuery = paperTradingKpiQuery;
    }

    public CognitionKpiResponse query(
            String symbol,
            String paperTradingFeedMode,
            String paperTradingSignalSource,
            String paperTradingStrategyType,
            String paperTradingInterval,
            String paperTradingAccountId,
            String decisionQualityOutcomeHorizonMinutes,
            String decisionQualityLookbackHours,
            String decisionQualityWindowAnchor) {
        log.info("接收到获取追因决策 KPI 指标报告请求");

        CognitionKpiResponse feedbackKpi = feedbackKpiQuery.query();
        CognitionKpiResponse agentKpi = agentExperienceKpiQuery.queryAgentChat();
        CognitionKpiResponse alertBriefKpi = agentExperienceKpiQuery.queryAlertBrief();
        CognitionKpiResponse decisionQualityKpi = decisionQualityKpiQuery.query(
                symbol,
                decisionQualityOutcomeHorizonMinutes,
                decisionQualityLookbackHours,
                decisionQualityWindowAnchor);
        CognitionKpiResponse paperTradingKpi = paperTradingKpiQuery.query(
                symbol,
                paperTradingFeedMode,
                paperTradingSignalSource,
                paperTradingStrategyType,
                paperTradingInterval,
                paperTradingAccountId
        );
        return CognitionKpiResponse.builder()
                .mttdMs(feedbackKpi.getMttdMs())
                .totalDecisions(feedbackKpi.getTotalDecisions())
                .acceptCount(feedbackKpi.getAcceptCount())
                .rejectCount(feedbackKpi.getRejectCount())
                .holdCount(feedbackKpi.getHoldCount())
                .unsureCount(feedbackKpi.getUnsureCount())
                .acceptedRecommendationRate(feedbackKpi.getAcceptedRecommendationRate())
                .decisionQualityFactCount(decisionQualityKpi.getDecisionQualityFactCount())
                .decisionQualitySuggestionCount(decisionQualityKpi.getDecisionQualitySuggestionCount())
                .decisionQualityFeedbackLinkedCount(decisionQualityKpi.getDecisionQualityFeedbackLinkedCount())
                .decisionQualityOutcomeLinkedCount(decisionQualityKpi.getDecisionQualityOutcomeLinkedCount())
                .decisionQualityEvidenceLinkedCount(decisionQualityKpi.getDecisionQualityEvidenceLinkedCount())
                .decisionQualityFeedbackLinkedRate(decisionQualityKpi.getDecisionQualityFeedbackLinkedRate())
                .decisionQualityOutcomeLinkedRate(decisionQualityKpi.getDecisionQualityOutcomeLinkedRate())
                .decisionQualityEvidenceLinkedRate(decisionQualityKpi.getDecisionQualityEvidenceLinkedRate())
                .decisionQualityModelSignalSuggestionCount(
                        decisionQualityKpi.getDecisionQualityModelSignalSuggestionCount())
                .decisionQualityModelSignalOutcomeLinkedCount(
                        decisionQualityKpi.getDecisionQualityModelSignalOutcomeLinkedCount())
                .decisionQualityModelSignalOutcomeLinkedRate(
                        decisionQualityKpi.getDecisionQualityModelSignalOutcomeLinkedRate())
                .decisionQualityReadinessStatus(decisionQualityKpi.getDecisionQualityReadinessStatus())
                .decisionQualityReadinessReason(decisionQualityKpi.getDecisionQualityReadinessReason())
                .decisionQualityMinSuggestionCount(decisionQualityKpi.getDecisionQualityMinSuggestionCount())
                .decisionQualityMaxSyntheticOutcomeRate(decisionQualityKpi.getDecisionQualityMaxSyntheticOutcomeRate())
                .decisionQualitySyntheticOutcomeRate(decisionQualityKpi.getDecisionQualitySyntheticOutcomeRate())
                .decisionQualityOutcomeEvaluatedCount(decisionQualityKpi.getDecisionQualityOutcomeEvaluatedCount())
                .decisionQualityOutcomeEvaluationCoverageRate(
                        decisionQualityKpi.getDecisionQualityOutcomeEvaluationCoverageRate())
                .decisionQualityOutcomeEvaluationInvalidCount(
                        decisionQualityKpi.getDecisionQualityOutcomeEvaluationInvalidCount())
                .decisionQualityOutcomeEvaluationInvalidRate(
                        decisionQualityKpi.getDecisionQualityOutcomeEvaluationInvalidRate())
                .decisionQualityAvgOutcomeEvaluationLagMs(
                        decisionQualityKpi.getDecisionQualityAvgOutcomeEvaluationLagMs())
                .decisionQualityLatestOutcomeEvaluatedAtMs(
                        decisionQualityKpi.getDecisionQualityLatestOutcomeEvaluatedAtMs())
                .decisionQualityScopeSymbol(decisionQualityKpi.getDecisionQualityScopeSymbol())
                .decisionQualityScopeOutcomeHorizonMinutes(
                        decisionQualityKpi.getDecisionQualityScopeOutcomeHorizonMinutes())
                .decisionQualityScopeLookbackHours(decisionQualityKpi.getDecisionQualityScopeLookbackHours())
                .decisionQualityScopeWindowAnchor(decisionQualityKpi.getDecisionQualityScopeWindowAnchor())
                .decisionQualitySourceBreakdown(decisionQualityKpi.getDecisionQualitySourceBreakdown())
                .decisionQualityHorizonBreakdown(decisionQualityKpi.getDecisionQualityHorizonBreakdown())
                .agentChatCount(agentKpi.getAgentChatCount())
                .agentGroundedCount(agentKpi.getAgentGroundedCount())
                .agentMissingEvidenceCount(agentKpi.getAgentMissingEvidenceCount())
                .agentGroundedRate(agentKpi.getAgentGroundedRate())
                .agentTraceableCount(agentKpi.getAgentTraceableCount())
                .agentTraceableRate(agentKpi.getAgentTraceableRate())
                .agentFeedbackCount(agentKpi.getAgentFeedbackCount())
                .agentHelpfulCount(agentKpi.getAgentHelpfulCount())
                .agentMisleadingCount(agentKpi.getAgentMisleadingCount())
                .agentHelpfulRate(agentKpi.getAgentHelpfulRate())
                .agentAdoptedCount(agentKpi.getAgentAdoptedCount())
                .agentIgnoredCount(agentKpi.getAgentIgnoredCount())
                .agentAdoptionRate(agentKpi.getAgentAdoptionRate())
                .alertBriefCount(alertBriefKpi.getAlertBriefCount())
                .alertBriefProvenanceWarningCount(alertBriefKpi.getAlertBriefProvenanceWarningCount())
                .alertBriefProvenanceWarningRate(alertBriefKpi.getAlertBriefProvenanceWarningRate())
                .paperTradingSignalCount(paperTradingKpi.getPaperTradingSignalCount())
                .paperTradingRealtimeCount(paperTradingKpi.getPaperTradingRealtimeCount())
                .paperTradingManualCount(paperTradingKpi.getPaperTradingManualCount())
                .paperTradingRealtimeRate(paperTradingKpi.getPaperTradingRealtimeRate())
                .paperTradingTraceableCount(paperTradingKpi.getPaperTradingTraceableCount())
                .paperTradingTraceableRate(paperTradingKpi.getPaperTradingTraceableRate())
                .paperTradingOutcomeCount(paperTradingKpi.getPaperTradingOutcomeCount())
                .paperTradingAvgReturnPct(paperTradingKpi.getPaperTradingAvgReturnPct())
                .paperTradingAvgMaxDrawdownPct(paperTradingKpi.getPaperTradingAvgMaxDrawdownPct())
                .paperTradingAvgWinRatePct(paperTradingKpi.getPaperTradingAvgWinRatePct())
                .paperTradingDirectionEvaluatedCount(paperTradingKpi.getPaperTradingDirectionEvaluatedCount())
                .paperTradingDirectionHitCount(paperTradingKpi.getPaperTradingDirectionHitCount())
                .paperTradingDirectionHitRate(paperTradingKpi.getPaperTradingDirectionHitRate())
                .paperTradingRiskEvaluatedCount(paperTradingKpi.getPaperTradingRiskEvaluatedCount())
                .paperTradingRiskBreachCount(paperTradingKpi.getPaperTradingRiskBreachCount())
                .paperTradingRiskBreachRate(paperTradingKpi.getPaperTradingRiskBreachRate())
                .paperTradingRiskBreachThresholdPct(paperTradingKpi.getPaperTradingRiskBreachThresholdPct())
                .paperTradingOutcomeMode(paperTradingKpi.getPaperTradingOutcomeMode())
                .paperTradingRiskMetricType(paperTradingKpi.getPaperTradingRiskMetricType())
                .paperTradingFixedHorizonOutcomeCount(paperTradingKpi.getPaperTradingFixedHorizonOutcomeCount())
                .paperTradingFixedHorizonHitRate(paperTradingKpi.getPaperTradingFixedHorizonHitRate())
                .paperTradingFixedHorizonAvgReturnBps(paperTradingKpi.getPaperTradingFixedHorizonAvgReturnBps())
                .paperTradingFixedHorizonAvgAlignedReturnBps(
                        paperTradingKpi.getPaperTradingFixedHorizonAvgAlignedReturnBps())
                .paperTradingFixedHorizonAvgMaeBps(paperTradingKpi.getPaperTradingFixedHorizonAvgMaeBps())
                .paperTradingFixedHorizonOutcomeMode(paperTradingKpi.getPaperTradingFixedHorizonOutcomeMode())
                .paperTradingFixedHorizonRiskMetricType(paperTradingKpi.getPaperTradingFixedHorizonRiskMetricType())
                .paperTradingFixedHorizonReadinessStatus(
                        paperTradingKpi.getPaperTradingFixedHorizonReadinessStatus())
                .paperTradingFixedHorizonReadinessReason(
                        paperTradingKpi.getPaperTradingFixedHorizonReadinessReason())
                .paperTradingScopeSymbol(paperTradingKpi.getPaperTradingScopeSymbol())
                .paperTradingScopeFeedMode(paperTradingKpi.getPaperTradingScopeFeedMode())
                .paperTradingScopeSignalSource(paperTradingKpi.getPaperTradingScopeSignalSource())
                .paperTradingScopeStrategyType(paperTradingKpi.getPaperTradingScopeStrategyType())
                .paperTradingScopeInterval(paperTradingKpi.getPaperTradingScopeInterval())
                .paperTradingScopeAccountId(paperTradingKpi.getPaperTradingScopeAccountId())
                .build();
    }

}
