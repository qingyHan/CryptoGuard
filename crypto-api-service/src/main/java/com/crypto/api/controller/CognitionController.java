package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.KpiEventService;
import com.crypto.api.cognition.sidecar.CognitionRouteOwnership;
import com.crypto.api.cognition.sidecar.CognitionPyClient;
import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.FlinkDryRunService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.DecisionQualitySourceKpi;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.sandbox.ReplayShareService;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.entity.AlertRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmPurpose;
import com.crypto.cognition.llm.LlmResponse;
import com.crypto.cognition.llm.FallbackStrategy;

import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.cognition.model.ModelDriftService;
import com.crypto.api.service.UserDashboardService;
import com.crypto.api.entity.UserDashboardEntity;
import com.crypto.cognition.feedback.ModelRetrainService;
import com.crypto.cognition.ops.FlinkScalingAdvisor;
import com.crypto.cognition.report.MonthlyReviewService;
import java.util.Optional;

/**
 * 认知层因果推断与主动协作控制器
 * <p>
 * 提供认知追因服务 REST API 接口，并全面升级支持多轮主动协作会话、NL 规则编译、
 * 历史 Dry-run 诊断沙箱以及反事实 (What-If) 指标轨迹对比回放。
 * </p>
 *
 * @author Qingyang Han
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/cognition")
@SuppressWarnings("deprecation") // P3 route ownership intentionally keeps legacy Java fallback services visible.
public class CognitionController {

    private static final double PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT = 2.0d;
    private static final String PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT = "CUMULATIVE_SNAPSHOT";
    private static final String PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN = "SNAPSHOT_MAX_DRAWDOWN";
    private static final String PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON = "FIXED_HORIZON";
    private static final String PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION = "MAX_ADVERSE_EXCURSION";
    private static final String PAPER_TRADING_FIXED_HORIZON_STATUS_READY = "READY";
    private static final String PAPER_TRADING_FIXED_HORIZON_STATUS_NO_SAMPLE = "NO_SAMPLE";
    private static final String PAPER_TRADING_FIXED_HORIZON_STATUS_UNAVAILABLE = "UNAVAILABLE";
    private static final String PAPER_TRADING_FIXED_HORIZON_REASON_READY = "fixed_horizon_samples_available";
    private static final String PAPER_TRADING_FIXED_HORIZON_REASON_NO_SAMPLE = "no_completed_fixed_horizon_outcome";
    private static final String PAPER_TRADING_FIXED_HORIZON_REASON_UNAVAILABLE =
            "fixed_horizon_read_model_unavailable";
    private static final String PAPER_TRADING_SCOPE_ALL = "ALL";
    private static final Set<String> PAPER_TRADING_FEED_MODES = Set.of("REALTIME", "MANUAL_DEBUG");
    private static final long DECISION_QUALITY_MIN_SUGGESTION_COUNT = 30L;
    private static final double DECISION_QUALITY_MAX_SYNTHETIC_OUTCOME_RATE = 0.2d;
    private static final String DECISION_QUALITY_WINDOW_ANCHOR_TRIGGER = "DECISION_TRIGGER_TS_MS";
    private static final String DECISION_QUALITY_WINDOW_ANCHOR_OUTCOME_EVALUATED = "OUTCOME_EVALUATED_AT_MS";

    private final WhyEngineService whyEngineService;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final ObjectMapper objectMapper;
    private final FeedbackLogger feedbackLogger;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final KpiEventService kpiEventService;

    // Phase 2 新增注入服务
    // [3.1.0] Java agent 与会话存储已退役，对话相关请求统一转发 Python 认知 Sidecar
    private final CognitionPyClient cognitionPyClient;
    private final CepRuleCompiler cepRuleCompiler;
    private final FlinkDryRunService flinkDryRunService;
    private final CounterfactualReplayService counterfactualReplayService;
    private final ReplayShareService replayShareService;
    private final LlmGateway llmGateway;

    // Phase 3 新增注入服务
    private final OpsCopilotService opsCopilotService;
    private final ModelDriftService modelDriftService;
    private final UserDashboardService userDashboardService;
    private final ModelRetrainService modelRetrainService;
    private final FlinkScalingAdvisor flinkScalingAdvisor;
    private final MonthlyReviewService monthlyReviewService;

    @Autowired
    public CognitionController(
            WhyEngineService whyEngineService,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ObjectMapper objectMapper,
            FeedbackLogger feedbackLogger,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            KpiEventService kpiEventService,
            CognitionPyClient cognitionPyClient,
            CepRuleCompiler cepRuleCompiler,
            FlinkDryRunService flinkDryRunService,
            CounterfactualReplayService counterfactualReplayService,
            ReplayShareService replayShareService,
            LlmGateway llmGateway,
            @Autowired(required = false) OpsCopilotService opsCopilotService,
            @Autowired(required = false) ModelDriftService modelDriftService,
            @Autowired(required = false) UserDashboardService userDashboardService,
            @Autowired(required = false) ModelRetrainService modelRetrainService,
            @Autowired(required = false) FlinkScalingAdvisor flinkScalingAdvisor,
            MonthlyReviewService monthlyReviewService) {
        this.whyEngineService = whyEngineService;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.objectMapper = objectMapper;
        this.feedbackLogger = feedbackLogger;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.kpiEventService = kpiEventService;
        this.cognitionPyClient = cognitionPyClient;
        this.cepRuleCompiler = cepRuleCompiler;
        this.flinkDryRunService = flinkDryRunService;
        this.counterfactualReplayService = counterfactualReplayService;
        this.replayShareService = replayShareService;
        this.llmGateway = llmGateway;
        this.opsCopilotService = opsCopilotService;
        this.modelDriftService = modelDriftService;
        this.userDashboardService = userDashboardService;
        this.modelRetrainService = modelRetrainService;
        this.flinkScalingAdvisor = flinkScalingAdvisor;
        this.monthlyReviewService = monthlyReviewService;
    }

    /**
     * 对指定预警记录执行 Why-Engine 深度追因分析并返回结构化因果叙事结果。
     */
    @GetMapping("/why/{alertId}")
    public ApiResponse<WhyResponse> getWhyAnalysis(@PathVariable("alertId") String alertId) {
        log.info("接收到 Why-Engine 追因分析请求，alertId={}", alertId);

        AlertRecord alert = null;
        try {
            Long id = Long.parseLong(alertId);
            alert = alertService.getAlertById(id);
        } catch (NumberFormatException e) {
            AlertRecordPO po = alertRecordMapper.selectOne(
                    new LambdaQueryWrapper<AlertRecordPO>().eq(AlertRecordPO::getAlertId, alertId)
            );
            if (po != null) {
                alert = po.toDTO();
            }
        }

        if (alert == null) {
            log.warn("未找到对应的预警记录，alertId={}", alertId);
            throw BusinessException.notFound("预警记录");
        }

        String payloadJson = "";
        try {
            payloadJson = objectMapper.writeValueAsString(alert.getMetadata());
        } catch (Exception e) {
            log.warn("序列化预警元数据失败: reason={}", exceptionType(e));
        }

        MarketEvent trigger = MarketEvent.builder()
                .eventId(alert.getAlertId())
                .eventType(alert.getAlertType() != null ? alert.getAlertType().name() : "ALERT")
                .symbol(alert.getSymbol())
                .triggerTime(alert.getTriggerTime() != null ? alert.getTriggerTime() : LocalDateTime.now())
                .message(alert.getMessage())
                .payloadJson(payloadJson)
                .build();

        WhyResponse whyResponse = whyEngineService.analyze(trigger);

        if (whyResponse != null && whyResponse.getSummary() != null) {
            try {
                alertService.updateAlertExplanation(alert.getId(), whyResponse.getSummary());
            } catch (Exception e) {
                log.error("异步更新预警归因解释失败: reason={}", exceptionType(e));
            }
        }

        return javaFallbackSuccess("/api/cognition/why/{alertId}", whyResponse);
    }

    /**
     * 上报风控决策反馈埋点日志。
     */
    @PostMapping("/feedback")
    @com.crypto.cognition.logging.RecordDecision(actionType = "SIGNAL_VERDICT")
    public ApiResponse<Void> submitFeedback(@RequestBody FeedbackRequest request) {
        log.info("接收到风控决策反馈上报请求: alertId={}, action={}", request.getAlertId(), request.getDecisionAction());
        feedbackLogger.logFeedbackAsync(request);
        return ApiResponse.success(null);
    }

    /**
     * 获取追因决策的 KPI 指标报告（包括中位决策耗时 MTTD）。
     */
    @GetMapping("/kpi")
    public ApiResponse<CognitionKpiResponse> getKpiReport(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String paperTradingFeedMode,
            @RequestParam(required = false) String paperTradingSignalSource,
            @RequestParam(required = false) String paperTradingStrategyType,
            @RequestParam(required = false) String paperTradingInterval,
            @RequestParam(required = false) String paperTradingAccountId,
            @RequestParam(required = false) String decisionQualityOutcomeHorizonMinutes,
            @RequestParam(required = false) String decisionQualityLookbackHours,
            @RequestParam(required = false) String decisionQualityWindowAnchor) {
        log.info("接收到获取追因决策 KPI 指标报告请求");

        CognitionKpiResponse feedbackKpi = queryFeedbackKpi();
        CognitionKpiResponse agentKpi = queryAgentChatKpi();
        CognitionKpiResponse alertBriefKpi = queryAlertBriefKpi();
        CognitionKpiResponse decisionQualityKpi = queryDecisionQualityFactKpi(
                decisionQualityKpiScope(
                        symbol,
                        decisionQualityOutcomeHorizonMinutes,
                        decisionQualityLookbackHours,
                        decisionQualityWindowAnchor
                ));
        CognitionKpiResponse paperTradingKpi = queryPaperTradingKpi(
                symbol,
                paperTradingFeedMode,
                paperTradingSignalSource,
                paperTradingStrategyType,
                paperTradingInterval,
                paperTradingAccountId
        );
        return ApiResponse.success(CognitionKpiResponse.builder()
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
                .build());
    }

    public ApiResponse<CognitionKpiResponse> getKpiReport() {
        return getKpiReport(null, null, null, null, null, null, null, null, null);
    }

    private CognitionKpiResponse queryFeedbackKpi() {
        String sql = "SELECT " +
                "    median(decision_latency_ms) as mttd_ms, " +
                "    count() as total_decisions, " +
                "    countIf(decision_action = 'ACCEPT') as accept_count, " +
                "    countIf(decision_action = 'REJECT') as reject_count, " +
                "    countIf(decision_action = 'UNSURE' OR decision_action = 'HOLD') as unsure_count, " +
                "    if(count() = 0, 0.0, toFloat64(countIf(decision_action = 'ACCEPT')) / count()) " +
                "      as accepted_recommendation_rate " +
                "  FROM cog_feedback_log";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .mttdMs(rs.getLong("mttd_ms"))
                            .totalDecisions(rs.getLong("total_decisions"))
                            .acceptCount(rs.getLong("accept_count"))
                            .rejectCount(rs.getLong("reject_count"))
                            .holdCount(rs.getLong("unsure_count"))
                            .unsureCount(rs.getLong("unsure_count"))
                            .acceptedRecommendationRate(rs.getDouble("accepted_recommendation_rate"))
                            .build();
                }
                return emptyCognitionKpi();
            });
        } catch (Exception e) {
            log.warn("从 ClickHouse 查询追因反馈 KPI 指标失败，反馈指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyCognitionKpi();
        }
    }

    private CognitionKpiResponse queryAgentChatKpi() {
        String sql = "SELECT " +
                "    countIf(event_type = 'agent_chat_response') as agent_chat_count, " +
                "    countIf(event_type = 'agent_chat_response' AND JSONExtractBool(extra_json, 'grounded')) " +
                "      as agent_grounded_count, " +
                "    countIf(event_type = 'agent_chat_response' AND NOT JSONExtractBool(extra_json, 'grounded')) " +
                "      as agent_missing_evidence_count, " +
                "    if(countIf(event_type = 'agent_chat_response') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_response' AND JSONExtractBool(extra_json, 'grounded'))) / " +
                "      countIf(event_type = 'agent_chat_response')) as agent_grounded_rate " +
                "  , countIf(event_type = 'agent_chat_response' " +
                "      AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "      AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0) as agent_traceable_count " +
                "  , if(countIf(event_type = 'agent_chat_response') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_response' " +
                "        AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "        AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0)) / " +
                "      countIf(event_type = 'agent_chat_response')) as agent_traceable_rate " +
                "  , countIf(event_type = 'agent_chat_feedback') as agent_feedback_count " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'HELPFUL') as agent_helpful_count " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'MISLEADING') as agent_misleading_count " +
                "  , if(countIf(event_type = 'agent_chat_feedback') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_feedback' " +
                "        AND JSONExtractString(extra_json, 'feedback') = 'HELPFUL')) / " +
                "      countIf(event_type = 'agent_chat_feedback')) as agent_helpful_rate " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED') as agent_adopted_count " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'IGNORED') as agent_ignored_count " +
                "  , if((countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED') + " +
                "      countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'IGNORED')) = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_feedback' " +
                "        AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED')) / " +
                "      (countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED') + " +
                "      countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'IGNORED'))) as agent_adoption_rate " +
                "  FROM cog_kpi_event";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .agentChatCount(rs.getLong("agent_chat_count"))
                            .agentGroundedCount(rs.getLong("agent_grounded_count"))
                            .agentMissingEvidenceCount(rs.getLong("agent_missing_evidence_count"))
                            .agentGroundedRate(rs.getDouble("agent_grounded_rate"))
                            .agentTraceableCount(rs.getLong("agent_traceable_count"))
                            .agentTraceableRate(rs.getDouble("agent_traceable_rate"))
                            .agentFeedbackCount(rs.getLong("agent_feedback_count"))
                            .agentHelpfulCount(rs.getLong("agent_helpful_count"))
                            .agentMisleadingCount(rs.getLong("agent_misleading_count"))
                            .agentHelpfulRate(rs.getDouble("agent_helpful_rate"))
                            .agentAdoptedCount(rs.getLong("agent_adopted_count"))
                            .agentIgnoredCount(rs.getLong("agent_ignored_count"))
                            .agentAdoptionRate(rs.getDouble("agent_adoption_rate"))
                            .build();
                }
                return emptyCognitionKpi();
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询 Agent Chat KPI 指标失败，保留反馈 KPI 并将 Agent 指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyCognitionKpi();
        }
    }

    private CognitionKpiResponse queryAlertBriefKpi() {
        String sql = "SELECT " +
                "    countIf(event_type = 'alert_brief_generated') as alert_brief_count, " +
                "    countIf(event_type = 'alert_brief_generated' " +
                "      AND JSONExtractBool(extra_json, 'hasProvenanceWarning')) " +
                "      as alert_brief_provenance_warning_count, " +
                "    if(countIf(event_type = 'alert_brief_generated') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'alert_brief_generated' " +
                "        AND JSONExtractBool(extra_json, 'hasProvenanceWarning'))) / " +
                "      countIf(event_type = 'alert_brief_generated')) " +
                "      as alert_brief_provenance_warning_rate " +
                "  FROM cog_kpi_event";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .alertBriefCount(rs.getLong("alert_brief_count"))
                            .alertBriefProvenanceWarningCount(
                                    rs.getLong("alert_brief_provenance_warning_count"))
                            .alertBriefProvenanceWarningRate(
                                    rs.getDouble("alert_brief_provenance_warning_rate"))
                            .build();
                }
                return emptyCognitionKpi();
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询告警简报 provenance KPI 失败，保留其他 KPI 并将简报 provenance 指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyCognitionKpi();
        }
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
                            .build();
                }
                return emptyDecisionQualityFactKpi(scope);
            });
            kpi.setDecisionQualitySourceBreakdown(queryDecisionQualitySourceBreakdown(scope));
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

    private CognitionKpiResponse queryPaperTradingKpi(
            String symbol,
            String paperTradingFeedMode,
            String paperTradingSignalSource,
            String paperTradingStrategyType,
            String paperTradingInterval,
            String paperTradingAccountId
    ) {
        PaperTradingKpiScope scope = paperTradingKpiScope(
                symbol,
                paperTradingFeedMode,
                paperTradingSignalSource,
                paperTradingStrategyType,
                paperTradingInterval,
                paperTradingAccountId
        );
        CognitionKpiResponse cumulativeKpi;
        String sql = "SELECT " +
                "    countIf(event_type = 'paper_trading_signal') as paper_trading_signal_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONExtractString(extra_json, 'feedMode') = 'REALTIME') " +
                "      as paper_trading_realtime_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONExtractString(extra_json, 'feedMode') = 'MANUAL_DEBUG') " +
                "      as paper_trading_manual_count, " +
                "    if(countIf(event_type = 'paper_trading_signal') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONExtractString(extra_json, 'feedMode') = 'REALTIME')) / " +
                "      countIf(event_type = 'paper_trading_signal')) as paper_trading_realtime_rate, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "      AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0) " +
                "      as paper_trading_traceable_count, " +
                "    if(countIf(event_type = 'paper_trading_signal') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "        AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0)) / " +
                "      countIf(event_type = 'paper_trading_signal')) as paper_trading_traceable_rate, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct')) as paper_trading_outcome_count, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct')) = 0, 0.0, " +
                "      avgIf(JSONExtractFloat(extra_json, 'resultTotalReturnPct'), " +
                "        event_type = 'paper_trading_signal' AND JSONHas(extra_json, 'resultTotalReturnPct'))) " +
                "      as paper_trading_avg_return_pct, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct')) = 0, 0.0, " +
                "      avgIf(JSONExtractFloat(extra_json, 'resultMaxDrawdownPct'), " +
                "        event_type = 'paper_trading_signal' AND JSONHas(extra_json, 'resultMaxDrawdownPct'))) " +
                "      as paper_trading_avg_max_drawdown_pct, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultWinRatePct')) = 0, 0.0, " +
                "      avgIf(JSONExtractFloat(extra_json, 'resultWinRatePct'), " +
                "        event_type = 'paper_trading_signal' AND JSONHas(extra_json, 'resultWinRatePct'))) " +
                "      as paper_trading_avg_win_rate_pct, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "      AND (JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "        OR JSONExtractString(extra_json, 'signal') = 'SELL')) " +
                "      as paper_trading_direction_evaluated_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "      AND ((JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "        AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') > 0) " +
                "        OR (JSONExtractString(extra_json, 'signal') = 'SELL' " +
                "        AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') < 0))) " +
                "      as paper_trading_direction_hit_count, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "      AND (JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "        OR JSONExtractString(extra_json, 'signal') = 'SELL')) = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "        AND ((JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "          AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') > 0) " +
                "          OR (JSONExtractString(extra_json, 'signal') = 'SELL' " +
                "          AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') < 0)))) / " +
                "      countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "        AND (JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "          OR JSONExtractString(extra_json, 'signal') = 'SELL'))) " +
                "      as paper_trading_direction_hit_rate, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct')) " +
                "      as paper_trading_risk_evaluated_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct') " +
                "      AND abs(JSONExtractFloat(extra_json, 'resultMaxDrawdownPct')) >= " +
                PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT + ") " +
                "      as paper_trading_risk_breach_count, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct')) = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultMaxDrawdownPct') " +
                "        AND abs(JSONExtractFloat(extra_json, 'resultMaxDrawdownPct')) >= " +
                PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT + ")) / " +
                "      countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultMaxDrawdownPct'))) " +
                "      as paper_trading_risk_breach_rate " +
                "  FROM cog_kpi_event";
        if (!scope.filterClause().isBlank()) {
            sql = sql + " WHERE " + scope.filterClause();
        }

        try {
            cumulativeKpi = clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .paperTradingSignalCount(rs.getLong("paper_trading_signal_count"))
                            .paperTradingRealtimeCount(rs.getLong("paper_trading_realtime_count"))
                            .paperTradingManualCount(rs.getLong("paper_trading_manual_count"))
                            .paperTradingRealtimeRate(rs.getDouble("paper_trading_realtime_rate"))
                            .paperTradingTraceableCount(rs.getLong("paper_trading_traceable_count"))
                            .paperTradingTraceableRate(rs.getDouble("paper_trading_traceable_rate"))
                            .paperTradingOutcomeCount(rs.getLong("paper_trading_outcome_count"))
                            .paperTradingAvgReturnPct(rs.getDouble("paper_trading_avg_return_pct"))
                            .paperTradingAvgMaxDrawdownPct(rs.getDouble("paper_trading_avg_max_drawdown_pct"))
                            .paperTradingAvgWinRatePct(rs.getDouble("paper_trading_avg_win_rate_pct"))
                            .paperTradingDirectionEvaluatedCount(rs.getLong("paper_trading_direction_evaluated_count"))
                            .paperTradingDirectionHitCount(rs.getLong("paper_trading_direction_hit_count"))
                            .paperTradingDirectionHitRate(rs.getDouble("paper_trading_direction_hit_rate"))
                            .paperTradingRiskEvaluatedCount(rs.getLong("paper_trading_risk_evaluated_count"))
                            .paperTradingRiskBreachCount(rs.getLong("paper_trading_risk_breach_count"))
                            .paperTradingRiskBreachRate(rs.getDouble("paper_trading_risk_breach_rate"))
                            .paperTradingRiskBreachThresholdPct(PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT)
                            .paperTradingOutcomeMode(PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT)
                            .paperTradingRiskMetricType(PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN)
                            .paperTradingScopeSymbol(scope.responseSymbol())
                            .paperTradingScopeFeedMode(scope.responseFeedMode())
                            .paperTradingScopeSignalSource(scope.responseSignalSource())
                            .paperTradingScopeStrategyType(scope.responseStrategyType())
                            .paperTradingScopeInterval(scope.responseInterval())
                            .paperTradingScopeAccountId(scope.responseAccountId())
                            .build();
                }
                return emptyPaperTradingKpi(scope);
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询模拟盘信号 KPI 指标失败，保留其他 KPI 并将模拟盘指标降级为 0: reason={}",
                    exceptionType(e));
            cumulativeKpi = emptyPaperTradingKpi(scope);
        }
        return mergePaperTradingKpi(cumulativeKpi, queryPaperTradingFixedHorizonKpi(scope));
    }

    private CognitionKpiResponse queryPaperTradingFixedHorizonKpi(PaperTradingKpiScope scope) {
        String sql = "SELECT " +
                "    count() as paper_trading_fixed_horizon_outcome_count, " +
                "    if(count() = 0, 0.0, " +
                "      toFloat64(countIf(outcome_label = 'HIT')) / count()) " +
                "      as paper_trading_fixed_horizon_hit_rate, " +
                "    if(count() = 0, 0.0, avg(return_bps)) " +
                "      as paper_trading_fixed_horizon_avg_return_bps, " +
                "    if(count() = 0, 0.0, avg(aligned_return_bps)) " +
                "      as paper_trading_fixed_horizon_avg_aligned_return_bps, " +
                "    if(count() = 0, 0.0, avg(max_adverse_excursion_bps)) " +
                "      as paper_trading_fixed_horizon_avg_mae_bps " +
                "  FROM ads_paper_trading_fixed_horizon_outcome_1m";
        if (!scope.fixedHorizonFilterClause().isBlank()) {
            sql = sql + " WHERE " + scope.fixedHorizonFilterClause();
        }

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    long outcomeCount = rs.getLong("paper_trading_fixed_horizon_outcome_count");
                    return CognitionKpiResponse.builder()
                            .paperTradingFixedHorizonOutcomeCount(outcomeCount)
                            .paperTradingFixedHorizonHitRate(
                                    rs.getDouble("paper_trading_fixed_horizon_hit_rate"))
                            .paperTradingFixedHorizonAvgReturnBps(
                                    rs.getDouble("paper_trading_fixed_horizon_avg_return_bps"))
                            .paperTradingFixedHorizonAvgAlignedReturnBps(
                                    rs.getDouble("paper_trading_fixed_horizon_avg_aligned_return_bps"))
                            .paperTradingFixedHorizonAvgMaeBps(
                                    rs.getDouble("paper_trading_fixed_horizon_avg_mae_bps"))
                            .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                            .paperTradingFixedHorizonRiskMetricType(
                                    PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                            .paperTradingFixedHorizonReadinessStatus(
                                    outcomeCount > 0
                                            ? PAPER_TRADING_FIXED_HORIZON_STATUS_READY
                                            : PAPER_TRADING_FIXED_HORIZON_STATUS_NO_SAMPLE)
                            .paperTradingFixedHorizonReadinessReason(
                                    outcomeCount > 0
                                            ? PAPER_TRADING_FIXED_HORIZON_REASON_READY
                                            : PAPER_TRADING_FIXED_HORIZON_REASON_NO_SAMPLE)
                            .build();
                }
                return emptyPaperTradingFixedHorizonKpi();
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询模拟盘 fixed-horizon KPI 指标失败，保留累计快照指标并将固定窗口指标降级为 0: reason={}",
                    exceptionType(e));
            return unavailablePaperTradingFixedHorizonKpi();
        }
    }

    private CognitionKpiResponse mergePaperTradingKpi(
            CognitionKpiResponse cumulativeKpi,
            CognitionKpiResponse fixedHorizonKpi
    ) {
        return CognitionKpiResponse.builder()
                .paperTradingSignalCount(cumulativeKpi.getPaperTradingSignalCount())
                .paperTradingRealtimeCount(cumulativeKpi.getPaperTradingRealtimeCount())
                .paperTradingManualCount(cumulativeKpi.getPaperTradingManualCount())
                .paperTradingRealtimeRate(cumulativeKpi.getPaperTradingRealtimeRate())
                .paperTradingTraceableCount(cumulativeKpi.getPaperTradingTraceableCount())
                .paperTradingTraceableRate(cumulativeKpi.getPaperTradingTraceableRate())
                .paperTradingOutcomeCount(cumulativeKpi.getPaperTradingOutcomeCount())
                .paperTradingAvgReturnPct(cumulativeKpi.getPaperTradingAvgReturnPct())
                .paperTradingAvgMaxDrawdownPct(cumulativeKpi.getPaperTradingAvgMaxDrawdownPct())
                .paperTradingAvgWinRatePct(cumulativeKpi.getPaperTradingAvgWinRatePct())
                .paperTradingDirectionEvaluatedCount(cumulativeKpi.getPaperTradingDirectionEvaluatedCount())
                .paperTradingDirectionHitCount(cumulativeKpi.getPaperTradingDirectionHitCount())
                .paperTradingDirectionHitRate(cumulativeKpi.getPaperTradingDirectionHitRate())
                .paperTradingRiskEvaluatedCount(cumulativeKpi.getPaperTradingRiskEvaluatedCount())
                .paperTradingRiskBreachCount(cumulativeKpi.getPaperTradingRiskBreachCount())
                .paperTradingRiskBreachRate(cumulativeKpi.getPaperTradingRiskBreachRate())
                .paperTradingRiskBreachThresholdPct(cumulativeKpi.getPaperTradingRiskBreachThresholdPct())
                .paperTradingOutcomeMode(cumulativeKpi.getPaperTradingOutcomeMode())
                .paperTradingRiskMetricType(cumulativeKpi.getPaperTradingRiskMetricType())
                .paperTradingFixedHorizonOutcomeCount(
                        fixedHorizonKpi.getPaperTradingFixedHorizonOutcomeCount())
                .paperTradingFixedHorizonHitRate(fixedHorizonKpi.getPaperTradingFixedHorizonHitRate())
                .paperTradingFixedHorizonAvgReturnBps(
                        fixedHorizonKpi.getPaperTradingFixedHorizonAvgReturnBps())
                .paperTradingFixedHorizonAvgAlignedReturnBps(
                        fixedHorizonKpi.getPaperTradingFixedHorizonAvgAlignedReturnBps())
                .paperTradingFixedHorizonAvgMaeBps(
                        fixedHorizonKpi.getPaperTradingFixedHorizonAvgMaeBps())
                .paperTradingFixedHorizonOutcomeMode(
                        fixedHorizonKpi.getPaperTradingFixedHorizonOutcomeMode())
                .paperTradingFixedHorizonRiskMetricType(
                        fixedHorizonKpi.getPaperTradingFixedHorizonRiskMetricType())
                .paperTradingFixedHorizonReadinessStatus(
                        fixedHorizonKpi.getPaperTradingFixedHorizonReadinessStatus())
                .paperTradingFixedHorizonReadinessReason(
                        fixedHorizonKpi.getPaperTradingFixedHorizonReadinessReason())
                .paperTradingScopeSymbol(cumulativeKpi.getPaperTradingScopeSymbol())
                .paperTradingScopeFeedMode(cumulativeKpi.getPaperTradingScopeFeedMode())
                .paperTradingScopeSignalSource(cumulativeKpi.getPaperTradingScopeSignalSource())
                .paperTradingScopeStrategyType(cumulativeKpi.getPaperTradingScopeStrategyType())
                .paperTradingScopeInterval(cumulativeKpi.getPaperTradingScopeInterval())
                .paperTradingScopeAccountId(cumulativeKpi.getPaperTradingScopeAccountId())
                .build();
    }

    private CognitionKpiResponse emptyCognitionKpi() {
        return CognitionKpiResponse.builder()
                .mttdMs(0)
                .totalDecisions(0)
                .acceptCount(0)
                .rejectCount(0)
                .holdCount(0)
                .unsureCount(0)
                .acceptedRecommendationRate(0.0)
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
                .decisionQualityScopeSymbol("ALL")
                .decisionQualityScopeOutcomeHorizonMinutes("ALL")
                .decisionQualityScopeLookbackHours("ALL")
                .decisionQualityScopeWindowAnchor(DECISION_QUALITY_WINDOW_ANCHOR_TRIGGER)
                .decisionQualitySourceBreakdown(List.of())
                .agentChatCount(0)
                .agentGroundedCount(0)
                .agentMissingEvidenceCount(0)
                .agentGroundedRate(0.0)
                .agentTraceableCount(0)
                .agentTraceableRate(0.0)
                .agentFeedbackCount(0)
                .agentHelpfulCount(0)
                .agentMisleadingCount(0)
                .agentHelpfulRate(0.0)
                .agentAdoptedCount(0)
                .agentIgnoredCount(0)
                .agentAdoptionRate(0.0)
                .alertBriefCount(0)
                .alertBriefProvenanceWarningCount(0)
                .alertBriefProvenanceWarningRate(0.0)
                .paperTradingSignalCount(0)
                .paperTradingRealtimeCount(0)
                .paperTradingManualCount(0)
                .paperTradingRealtimeRate(0.0)
                .paperTradingTraceableCount(0)
                .paperTradingTraceableRate(0.0)
                .paperTradingOutcomeCount(0)
                .paperTradingAvgReturnPct(0.0)
                .paperTradingAvgMaxDrawdownPct(0.0)
                .paperTradingAvgWinRatePct(0.0)
                .paperTradingDirectionEvaluatedCount(0)
                .paperTradingDirectionHitCount(0)
                .paperTradingDirectionHitRate(0.0)
                .paperTradingRiskEvaluatedCount(0)
                .paperTradingRiskBreachCount(0)
                .paperTradingRiskBreachRate(0.0)
                .paperTradingRiskBreachThresholdPct(PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT)
                .paperTradingOutcomeMode(PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT)
                .paperTradingRiskMetricType(PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN)
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingScopeSymbol(PAPER_TRADING_SCOPE_ALL)
                .paperTradingScopeFeedMode(PAPER_TRADING_SCOPE_ALL)
                .paperTradingScopeSignalSource(PAPER_TRADING_SCOPE_ALL)
                .paperTradingScopeStrategyType(PAPER_TRADING_SCOPE_ALL)
                .paperTradingScopeInterval(PAPER_TRADING_SCOPE_ALL)
                .paperTradingScopeAccountId(PAPER_TRADING_SCOPE_ALL)
                .build();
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
                .decisionQualitySourceBreakdown(List.of())
                .build();
    }

    private CognitionKpiResponse emptyPaperTradingKpi(PaperTradingKpiScope scope) {
        return CognitionKpiResponse.builder()
                .paperTradingTraceableCount(0)
                .paperTradingTraceableRate(0.0)
                .paperTradingRiskBreachThresholdPct(PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT)
                .paperTradingOutcomeMode(PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT)
                .paperTradingRiskMetricType(PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN)
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingScopeSymbol(scope.responseSymbol())
                .paperTradingScopeFeedMode(scope.responseFeedMode())
                .paperTradingScopeSignalSource(scope.responseSignalSource())
                .paperTradingScopeStrategyType(scope.responseStrategyType())
                .paperTradingScopeInterval(scope.responseInterval())
                .paperTradingScopeAccountId(scope.responseAccountId())
                .build();
    }

    private CognitionKpiResponse emptyPaperTradingFixedHorizonKpi() {
        return CognitionKpiResponse.builder()
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingFixedHorizonReadinessStatus(PAPER_TRADING_FIXED_HORIZON_STATUS_NO_SAMPLE)
                .paperTradingFixedHorizonReadinessReason(PAPER_TRADING_FIXED_HORIZON_REASON_NO_SAMPLE)
                .build();
    }

    private CognitionKpiResponse unavailablePaperTradingFixedHorizonKpi() {
        return CognitionKpiResponse.builder()
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingFixedHorizonReadinessStatus(PAPER_TRADING_FIXED_HORIZON_STATUS_UNAVAILABLE)
                .paperTradingFixedHorizonReadinessReason(PAPER_TRADING_FIXED_HORIZON_REASON_UNAVAILABLE)
                .build();
    }

    private PaperTradingKpiScope paperTradingKpiScope(
            String symbol,
            String paperTradingFeedMode,
            String paperTradingSignalSource,
            String paperTradingStrategyType,
            String paperTradingInterval,
            String paperTradingAccountId
    ) {
        return new PaperTradingKpiScope(
                normalizeKpiSymbol(symbol),
                normalizePaperTradingFeedMode(paperTradingFeedMode),
                normalizeSafeUpperToken(paperTradingSignalSource),
                normalizeSafeUpperToken(paperTradingStrategyType),
                normalizePaperTradingInterval(paperTradingInterval),
                normalizePaperTradingAccountId(paperTradingAccountId)
        );
    }

    private DecisionQualityKpiScope decisionQualityKpiScope(
            String symbol,
            String decisionQualityOutcomeHorizonMinutes,
            String decisionQualityLookbackHours,
            String decisionQualityWindowAnchor
    ) {
        return new DecisionQualityKpiScope(
                normalizeKpiSymbol(symbol),
                normalizeDecisionQualityOutcomeHorizonMinutes(decisionQualityOutcomeHorizonMinutes),
                normalizeDecisionQualityLookbackHours(decisionQualityLookbackHours),
                normalizeDecisionQualityWindowAnchor(decisionQualityWindowAnchor)
        );
    }

    private String normalizeKpiSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        String normalized = symbol.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z0-9._:-]{1,40}") ? normalized : null;
    }

    private String normalizePaperTradingFeedMode(String paperTradingFeedMode) {
        if (paperTradingFeedMode == null || paperTradingFeedMode.isBlank()) {
            return null;
        }
        String normalized = paperTradingFeedMode.trim().toUpperCase(Locale.ROOT);
        return PAPER_TRADING_FEED_MODES.contains(normalized) ? normalized : null;
    }

    private String normalizeSafeUpperToken(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z0-9._:-]{1,40}") ? normalized : null;
    }

    private String normalizePaperTradingInterval(String interval) {
        if (interval == null || interval.isBlank()) {
            return null;
        }
        String normalized = interval.trim().toLowerCase(Locale.ROOT);
        return normalized.matches("[0-9]{1,4}[smhdw]") ? normalized : null;
    }

    private String normalizePaperTradingAccountId(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return null;
        }
        String normalized = accountId.trim();
        return normalized.matches("[A-Za-z0-9._:-]{1,80}") ? normalized : null;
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

    private record PaperTradingKpiScope(
            String symbol,
            String feedMode,
            String signalSource,
            String strategyType,
            String interval,
            String accountId
    ) {
        String filterClause() {
            List<String> filters = new java.util.ArrayList<>();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (feedMode != null) {
                filters.add("JSONExtractString(extra_json, 'feedMode') = '" + feedMode + "'");
            }
            if (signalSource != null) {
                filters.add("JSONExtractString(extra_json, 'signalSource') = '" + signalSource + "'");
            }
            if (strategyType != null) {
                filters.add("JSONExtractString(extra_json, 'strategyType') = '" + strategyType + "'");
            }
            if (interval != null) {
                filters.add("JSONExtractString(extra_json, 'interval') = '" + interval + "'");
            }
            if (accountId != null) {
                filters.add("JSONExtractString(extra_json, 'accountId') = '" + accountId + "'");
            }
            return String.join(" AND ", filters);
        }

        String fixedHorizonFilterClause() {
            List<String> filters = new java.util.ArrayList<>();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (feedMode != null) {
                filters.add("feed_mode = '" + feedMode + "'");
            }
            if (signalSource != null) {
                filters.add("signal_source = '" + signalSource + "'");
            }
            if (strategyType != null) {
                filters.add("strategy_type = '" + strategyType + "'");
            }
            if (interval != null) {
                filters.add("timeframe = '" + interval + "'");
            }
            if (accountId != null) {
                filters.add("account_id = '" + accountId + "'");
            }
            return String.join(" AND ", filters);
        }

        String responseSymbol() {
            return symbol == null ? PAPER_TRADING_SCOPE_ALL : symbol;
        }

        String responseFeedMode() {
            return feedMode == null ? PAPER_TRADING_SCOPE_ALL : feedMode;
        }

        String responseSignalSource() {
            return signalSource == null ? PAPER_TRADING_SCOPE_ALL : signalSource;
        }

        String responseStrategyType() {
            return strategyType == null ? PAPER_TRADING_SCOPE_ALL : strategyType;
        }

        String responseInterval() {
            return interval == null ? PAPER_TRADING_SCOPE_ALL : interval;
        }

        String responseAccountId() {
            return accountId == null ? PAPER_TRADING_SCOPE_ALL : accountId;
        }
    }

    private record DecisionQualityKpiScope(
            String symbol,
            Integer outcomeHorizonMinutes,
            Integer lookbackHours,
            String windowAnchor
    ) {
        String filterClause() {
            List<String> filters = new java.util.ArrayList<>();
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
            List<String> filters = new java.util.ArrayList<>();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (lookbackHours != null) {
                filters.add("((" + currentWindowCondition() + ") OR (" + previousWindowCondition() + "))");
            }
            return String.join(" AND ", filters);
        }

        String responseSymbol() {
            return symbol == null ? PAPER_TRADING_SCOPE_ALL : symbol;
        }

        String responseOutcomeHorizonMinutes() {
            return outcomeHorizonMinutes == null ? PAPER_TRADING_SCOPE_ALL : String.valueOf(outcomeHorizonMinutes);
        }

        String responseLookbackHours() {
            return lookbackHours == null ? PAPER_TRADING_SCOPE_ALL : String.valueOf(lookbackHours);
        }

        String responseWindowAnchor() {
            return windowAnchor;
        }
    }

    private record DecisionQualityReadiness(String status, String reason) {
    }

    /**
     * [卡 1.10] 接收前端 KPI 事件埋点（alert_view / alert_action / evidence_drilldown 等）。
     * <p>
     * 设计目标：以最低代价收集"用户从看到告警 → 完成决策"全生命周期的耗时分布，
     * 为退出门指标"告警→决策耗时下降 ≥ 30%"提供基线数据。
     * </p>
     * <p>
     * 表 {@code cog_kpi_event}（DDL 详见 docker/clickhouse/init/20-layered-schema.sql）
     * 已存在则直接写入；不存在时降级为仅日志记录（不阻断主流程）。
     * </p>
     */
    @PostMapping("/kpi/event")
    public ApiResponse<Void> trackKpiEvent(@RequestBody KpiEventRequest request) {
        if (request == null || request.getEventType() == null || request.getEventType().isBlank()) {
            return ApiResponse.success(null);
        }
        try {
            kpiEventService.recordRawEvent(
                    request.getEventType(),
                    request.getAlertId(),
                    request.getSymbol(),
                    request.getLatencyMs(),
                    request.getClientTs(),
                    request.getExtra()
            );
        } catch (Exception e) {
            log.info("KPI 事件埋点写入失败，已降级为不阻断主流程: type={} alertId={} symbol={} reason={}",
                    request.getEventType(), request.getAlertId(), request.getSymbol(), e.getClass().getSimpleName());
        }
        return ApiResponse.success(null);
    }

    /** [卡 1.10] KPI 事件埋点 DTO，与前端 trackKpiEvent payload 对齐。 */
    @Data
    public static class KpiEventRequest {
        private String eventType;
        private String alertId;
        private String symbol;
        private Long latencyMs;
        private Long clientTs;
        private String extra;
    }

    // ══════════════════════════════════════════════════════════
    // Phase 2 新增：多轮会话聊天与会话管理 REST API
    // ══════════════════════════════════════════════════════════

    @Data
    public static class ChatRequest {
        private String sessionId;
        private String symbol;
        private String message;
    }

    /**
     * 发起多轮智能对话（执行 ReAct 闭环思考行动观察循环，返回推理过程及答案）
     */
    @PostMapping("/chat")
    public ApiResponse<JsonNode> runChatSession(@RequestBody ChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            return ApiResponse.error(400, "对话内容 message 不能为空");
        }
        Long userId = CurrentUserContext.userIdOrNull();
        Map<String, Object> payload = new HashMap<>(4);
        payload.put("sessionId", request.getSessionId());
        payload.put("symbol", request.getSymbol() != null ? request.getSymbol() : "BTC-USDT");
        payload.put("query", request.getMessage());
        payload.put("userId", userId);
        return forwardToPy(() -> cognitionPyClient.post(pythonPath("/api/cognition/chat"), payload), "对话");
    }

    /**
     * 获取当前登录用户的历史会话列表（按 userId 隔离，转发 Python Sidecar）。
     */
    @GetMapping("/chat/sessions")
    public ApiResponse<JsonNode> listSessions() {
        String q = userIdQuery();
        return forwardToPy(() -> cognitionPyClient.get(pythonPath("/api/cognition/chat/sessions") + q), "会话列表");
    }

    /**
     * 获取指定会话的历史对话详情（按 userId 校验归属，转发 Python Sidecar）。
     */
    @GetMapping("/chat/sessions/{sessionId}/messages")
    public ApiResponse<JsonNode> getSessionMessages(@PathVariable("sessionId") String sessionId) {
        String q = userIdQuery();
        return forwardToPy(
                () -> cognitionPyClient.get(
                        pythonPath("/api/cognition/chat/sessions/{sessionId}/messages",
                                Map.of("sessionId", sessionId)) + q),
                "会话消息");
    }

    /**
     * 级联删除指定会话及其关联消息/步骤（按 userId 校验归属，转发 Python Sidecar）。
     */
    @DeleteMapping("/chat/sessions/{sessionId}")
    public ApiResponse<JsonNode> deleteSession(@PathVariable("sessionId") String sessionId) {
        String q = userIdQuery();
        return forwardToPy(
                () -> cognitionPyClient.delete(pythonPath("/api/cognition/chat/sessions/{sessionId}",
                        Map.of("sessionId", sessionId)) + q),
                "删除会话");
    }

    private static String pythonPath(String javaPath) {
        return CognitionRouteOwnership.require(javaPath).pythonPath();
    }

    private static String pythonPath(String javaPath, Map<String, String> pathVariables) {
        return CognitionRouteOwnership.require(javaPath).pythonPath(pathVariables);
    }

    /** 当前登录用户 id 的查询串（?userId=N）；匿名/无登录态时返回空串。 */
    private String userIdQuery() {
        Long userId = CurrentUserContext.userIdOrNull();
        return userId == null ? "" : "?userId=" + userId;
    }

    /** 统一的 Python Sidecar 转发包装：异常 → 503，成功 → 统一 ApiResponse。 */
    private ApiResponse<JsonNode> forwardToPy(PyCall call, String action) {
        try {
            return ApiResponse.success(call.execute());
        } catch (CognitionPyClient.CognitionPyException e) {
            log.error("Python 认知 Sidecar [{}] 调用失败: status={}, reason={}",
                    action, e.getStatusCode(), exceptionType(e));
            return ApiResponse.error(503, "认知服务暂不可用，请稍后重试");
        }
    }

    @FunctionalInterface
    private interface PyCall {
        JsonNode execute() throws CognitionPyClient.CognitionPyException;
    }

    // ══════════════════════════════════════════════════════════
    // Phase 2 新增：Flink CEP 规则热注入与沙箱模拟 REST API
    // ══════════════════════════════════════════════════════════

    @Data
    public static class CepCompileRequest {
        private String symbol;
        private String rule;
    }

    /**
     * 自然语言规则编译接口：将自然语言编译为 Flink CEP JSON IR，带 24h 滑窗硬防爆栏
     */
    @PostMapping("/cep/compile")
    @com.crypto.cognition.logging.RecordDecision(actionType = "CEP_CHANGE")
    public ApiResponse<String> compileCepRule(@RequestBody CepCompileRequest request) {
        String symbol = request.getSymbol() != null ? request.getSymbol() : "BTCUSDT";
        log.info("自然语言规则编译请求: symbol={}, rule='{}'", symbol, request.getRule());
        String compiledJson = cepRuleCompiler.compile(request.getRule(), symbol);
        return javaFallbackSuccess("/api/cognition/cep/compile", compiledJson);
    }

    @Data
    public static class CepDryRunRequest {
        private String compiledRuleJson;
    }

    /**
     * 30天历史数据 Dry-Run 诊断接口：在 Mini-Cluster 级内存数据上回放规则并返回评估诊断
     */
    @PostMapping("/cep/dryrun")
    public ApiResponse<FlinkDryRunService.FlinkDryRunResult> dryRunCepRule(@RequestBody CepDryRunRequest request) {
        log.info("规则 Dry-run 诊断回放请求");
        FlinkDryRunService.FlinkDryRunResult result = flinkDryRunService.dryRun(request.getCompiledRuleJson());
        return ApiResponse.success(result);
    }

    @Data
    public static class SandboxReplayRequest {
        private String symbol;
        private String targetTime;
        private String excludeWhaleTxHash;
    }

    /**
     * What-If 反事实模拟沙箱接口：模拟排除指定鲸鱼大单时价格与 RSI 量化指标的双轨收敛偏差
     */
    @PostMapping("/sandbox/replay")
    @com.crypto.cognition.logging.RecordDecision(actionType = "REPLAY_RUN")
    public ApiResponse<CounterfactualReplayService.ReplayResult> replayCounterfactual(@RequestBody SandboxReplayRequest request) {
        String symbol = request.getSymbol() != null ? request.getSymbol() : "BTCUSDT";
        log.info("What-If 反事实模拟沙箱请求: symbol={}, targetTime={}, excludeHash={}",
                symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        CounterfactualReplayService.ReplayResult result = counterfactualReplayService.replay(symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        return ApiResponse.success(result);
    }

    @Data
    public static class ShareReplayRequest {
        private long userId;
        private String title;
        private String description;
        private String symbol;
        private String eventTime; // "yyyy-MM-dd HH:mm:ss"
        private String mutationSpec;
        private String postOutcomeAnalysis;
    }

    /**
     * 匿名分享反事实 What-If 回放至公共画廊
     */
    @PostMapping("/sandbox/share")
    public ApiResponse<String> shareReplay(@RequestBody ShareReplayRequest request) {
        log.info("分享反事实回放请求: userId={}, title={}, symbol={}",
                request.getUserId(), request.getTitle(), request.getSymbol());
        java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        LocalDateTime eventTime = LocalDateTime.parse(request.getEventTime().replace("T", " ").substring(0, 19), formatter);

        String sharedId = replayShareService.shareReplay(
                request.getUserId(),
                request.getTitle(),
                request.getDescription(),
                request.getSymbol(),
                eventTime,
                request.getMutationSpec(),
                request.getPostOutcomeAnalysis()
        );
        return ApiResponse.success(sharedId);
    }

    /**
     * 获取公共匿名共享画廊列表
     */
    @GetMapping("/sandbox/gallery")
    public ApiResponse<List<ReplayShareService.SharedReplayDto>> getGallery(
            @RequestParam(value = "symbol", required = false) String symbol,
            @RequestParam(value = "sortBy", required = false, defaultValue = "CREATED") String sortBy,
            @RequestParam(value = "limit", required = false, defaultValue = "20") int limit) {
        log.info("获取公共匿名共享画廊请求: symbol={}, sortBy={}, limit={}", symbol, sortBy, limit);
        List<ReplayShareService.SharedReplayDto> gallery = replayShareService.listSharedReplays(symbol, sortBy, limit);
        return ApiResponse.success(gallery);
    }

    /**
     * 为公共画廊中的某条匿名共享回放点赞热度加一
     */
    @PostMapping("/sandbox/gallery/{id}/like")
    public ApiResponse<Boolean> likeSharedReplay(@PathVariable("id") String id) {
        log.info("点赞公共画廊回放记录: id={}", id);
        boolean success = replayShareService.likeReplay(id);
        return ApiResponse.success(success);
    }

    @Data
    public static class DqDiagnoseRequest {
        private String symbol;
        private String source;
        private long eventTime;
        private int totalCount;
        private int clockSkewCount;
        private int latencySpikeCount;
        private int seqGapCount;
        private double avgDqScore;
        private List<String> reasonCodes;
        private List<String> reasonDetails;
    }

    @Data
    public static class DqDiagnoseResponse {
        private String cause;
        private float confidence;
        private String suggestedAction;
        private String reason;
    }

    /**
     * 数据质量异常因果诊断接口 (3.1)
     * <p>对聚合窗口内的数据质量指标进行智能因果归因与自愈处方生成，优先采用大模型诊断，失败时退避为规则引擎</p>
     */
    @PostMapping("/diagnose")
    public ApiResponse<DqDiagnoseResponse> diagnoseDqAnomalies(@RequestBody DqDiagnoseRequest request) {
        log.info("接收到数据质量因果自愈诊断请求: symbol={}, source={}, total={}",
                request.getSymbol(), request.getSource(), request.getTotalCount());

        String systemPrompt = "You are an expert crypto data quality diagnostic engine. Analyze the given 5-second aggregated data quality metrics for a symbol and source, and diagnose the most likely root cause.\n" +
                "Return ONLY a valid JSON object matching this schema:\n" +
                "{\n" +
                "  \"cause\": \"clock_skew\" | \"latency_spike\" | \"seq_gap\" | \"unknown\",\n" +
                "  \"confidence\": float (between 0.0 and 1.0),\n" +
                "  \"suggestedAction\": \"quarantine\" | \"throttle\" | \"warn\" | \"ignore\",\n" +
                "  \"reason\": \"Brief explanation of the diagnosis\"\n" +
                "}";

        String userMessage = String.format(
                "Metrics for symbol: %s, source: %s\n" +
                "Event time: %d\n" +
                "Total items: %d\n" +
                "Clock skew anomalies: %d\n" +
                "Latency spike anomalies: %d\n" +
                "Sequence gap anomalies: %d\n" +
                "Average DQ Score: %.4f\n" +
                "Distinct reason codes: %s\n" +
                "Reason details: %s",
                request.getSymbol(), request.getSource(), request.getEventTime(),
                request.getTotalCount(), request.getClockSkewCount(), request.getLatencySpikeCount(),
                request.getSeqGapCount(), request.getAvgDqScore(),
                request.getReasonCodes() != null ? request.getReasonCodes().toString() : "[]",
                request.getReasonDetails() != null ? request.getReasonDetails().toString() : "[]"
        );

        LlmRequest llmRequest = LlmRequest.builder()
                .purpose(LlmPurpose.DQ_DIAGNOSTIC)
                .systemPrompt(systemPrompt)
                .userMessage(userMessage)
                .budgetTokens(2000)
                .temperature(0.1) // 降低温度以确保高确定性的 JSON 输出
                .fallbackStrategy(FallbackStrategy.SMALLER_MODEL)
                .build();

        DqDiagnoseResponse response = null;
        try {
            LlmResponse llmResponse = llmGateway.complete(llmRequest);
            String content = llmResponse.getContent().trim();
            
            // 去除 markdown 标记
            if (content.startsWith("```json")) {
                content = content.substring(7);
            } else if (content.startsWith("```")) {
                content = content.substring(3);
            }
            if (content.endsWith("```")) {
                content = content.substring(0, content.length() - 3);
            }
            content = content.trim();

            response = objectMapper.readValue(content, DqDiagnoseResponse.class);
            log.info("LLM 诊断成功: cause={}, confidence={}", response.getCause(), response.getConfidence());
        } catch (Exception e) {
            log.warn("LLM 诊断失败或格式损坏，将使用规则引擎降级诊断: reason={}",
                    exceptionType(e));
        }

        // 规则自愈退避防线
        if (response == null || response.getCause() == null) {
            response = new DqDiagnoseResponse();
            if (request.getClockSkewCount() > 0 && request.getClockSkewCount() >= request.getLatencySpikeCount() && request.getClockSkewCount() >= request.getSeqGapCount()) {
                response.setCause("clock_skew");
                response.setConfidence(0.90f);
                response.setSuggestedAction("throttle");
                response.setReason("规则自愈退避防线：检测到大量时钟偏置异常 (clock_skew)。");
            } else if (request.getLatencySpikeCount() > 0 && request.getLatencySpikeCount() >= request.getClockSkewCount() && request.getLatencySpikeCount() >= request.getSeqGapCount()) {
                response.setCause("latency_spike");
                response.setConfidence(0.85f);
                response.setSuggestedAction("warn");
                response.setReason("规则自愈退避防线：检测到网路延迟大 (latency_spike)。");
            } else if (request.getSeqGapCount() > 0 && request.getSeqGapCount() >= request.getClockSkewCount() && request.getSeqGapCount() >= request.getLatencySpikeCount()) {
                response.setCause("seq_gap");
                response.setConfidence(0.80f);
                response.setSuggestedAction("quarantine");
                response.setReason("规则自愈退避防线：检测到序列递增不连续异常 (seq_gap)。");
            } else {
                response.setCause("unknown");
                response.setConfidence(0.50f);
                response.setSuggestedAction("ignore");
                response.setReason("规则自愈退避防线：未识别出明显的数据异常特征模式。");
            }
        }

        return ApiResponse.success(response);
    }

    // ══════════════════════════════════════════════════════════
    // Phase 3 & 4 新增：Ops 诊断、模型漂移影子流、主动学习与 Flink 预测性扩缩容
    // ══════════════════════════════════════════════════════════

    @Data
    public static class OpsDiagnoseRequest {
        private String serviceName;
        private String errorMessage;
        private String stackTrace;
    }

    /**
     * 手动触发 Ops Copilot 故障归因分析接口 (3.4)
     */
    @PostMapping("/ops/diagnose")
    public ApiResponse<OpsCopilotService.DiagnosisResult> diagnoseOps(@RequestBody OpsDiagnoseRequest request) {
        log.info("接收到 Ops Copilot 手动故障诊断请求: service={}", request.getServiceName());
        if (opsCopilotService == null) {
            throw new IllegalStateException("OpsCopilotService is not initialized");
        }
        OpsCopilotService.DiagnosisResult result = opsCopilotService.diagnose(
                request.getServiceName(), request.getErrorMessage(), request.getStackTrace()
        );
        // JAVA_ONLY：OpsCopilotService 只走 Java LlmGateway，不存在 Python 主路径，
        // 因此不附加跨运行时 source / fallbackReason 审计字段。
        return ApiResponse.success(result);
    }

    @Data
    public static class ModelDriftCheckRequest {
        private double currentMae;
        private String activeModelVersion;
        private String candidateModelVersion;
        private String candidateModelPath;
    }

    /**
     * 手动触发模型漂移评估与影子流热切换接口 (3.5)
     */
    @PostMapping("/model/drift-check")
    public ApiResponse<Boolean> checkModelDrift(@RequestBody ModelDriftCheckRequest request) {
        log.info("接收到模型漂移监测与影子切换请求: active={}, candidate={}",
                request.getActiveModelVersion(), request.getCandidateModelVersion());
        if (modelDriftService == null) {
            throw new IllegalStateException("ModelDriftService is not initialized");
        }
        boolean triggered = modelDriftService.checkDriftAndSwitch(
                request.getCurrentMae(),
                request.getActiveModelVersion(),
                request.getCandidateModelVersion(),
                request.getCandidateModelPath()
        );
        return ApiResponse.success(triggered);
    }

    @Data
    public static class ModelRetrainRequest {
        private String modelName;
    }

    /**
     * 手动/定时触发主动学习反馈重训管道评估接口 (3.7)
     */
    @PostMapping("/model/retrain")
    public ApiResponse<String> retrainModel(@RequestBody ModelRetrainRequest request) {
        log.info("接收到主动学习再训练评估请求: modelName={}", request.getModelName());
        if (modelRetrainService == null) {
            throw new IllegalStateException("ModelRetrainService is not initialized");
        }
        Optional<String> newVersion = modelRetrainService.evaluateAndTriggerRetrain(request.getModelName());
        return ApiResponse.success(newVersion.orElse(""));
    }

    @Data
    public static class ScalingSuggestionsRequest {
        private FlinkScalingAdvisor.ScalingMetrics metrics;
        private List<FlinkScalingAdvisor.MacroCalendarEvent> events;
        private int currentParallelism;
        private int slotsPerTaskManager;
    }

    /**
     * Flink 预测性智能化弹性扩缩容容量建议接口 (3.8)
     */
    @PostMapping("/scaling/suggestions")
    public ApiResponse<FlinkScalingAdvisor.ScalingSuggestion> getScalingSuggestions(@RequestBody ScalingSuggestionsRequest request) {
        log.info("接收到 Flink 弹性扩缩容建议评估请求");
        if (flinkScalingAdvisor == null) {
            throw new IllegalStateException("FlinkScalingAdvisor is not initialized");
        }
        FlinkScalingAdvisor.ScalingSuggestion suggestion = flinkScalingAdvisor.suggestScaling(
                request.getMetrics(),
                request.getEvents(),
                request.getCurrentParallelism(),
                request.getSlotsPerTaskManager()
        );
        return ApiResponse.success(suggestion);
    }

    @Data
    public static class DashboardSaveRequest {
        private String id;
        private Long userId;
        private String title;
        private String viewSpec;
    }

    /**
     * 保存/更新用户自定义 Living 看板接口 (3.6)
     */
    @PostMapping("/dashboard/save")
    public ApiResponse<UserDashboardEntity> saveDashboard(@RequestBody DashboardSaveRequest request) {
        log.info("接收到保存看板请求: title={}, userId={}", request.getTitle(), request.getUserId());
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        UserDashboardEntity saved = userDashboardService.save(
                request.getId(), request.getUserId(), request.getTitle(), request.getViewSpec()
        );
        return ApiResponse.success(saved);
    }

    /**
     * 读取指定自定义看板接口 (3.6)
     */
    @GetMapping("/dashboard/load/{id}")
    public ApiResponse<UserDashboardEntity> loadDashboard(@PathVariable("id") String id) {
        log.info("接收到加载看板请求: id={}", id);
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        Optional<UserDashboardEntity> dashboard = userDashboardService.load(id);
        return dashboard.map(ApiResponse::success)
                .orElseGet(() -> ApiResponse.success(null));
    }

    @Data
    public static class DashboardShareRequest {
        private String id;
        private Long userId;
    }

    /**
     * 授权生成高抗碰撞 SHA-256 看板共享提取码接口 (3.6)
     */
    @PostMapping("/dashboard/share")
    public ApiResponse<String> shareDashboard(@RequestBody DashboardShareRequest request) {
        log.info("接收到分享看板授权请求: id={}, userId={}", request.getId(), request.getUserId());
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        String shareCode = userDashboardService.share(request.getId(), request.getUserId());
        return ApiResponse.success(shareCode);
    }

    /**
     * 根据共享提取码拉取公开分享的看板接口 (3.6)
     */
    @GetMapping("/dashboard/share/{shareCode}")
    public ApiResponse<UserDashboardEntity> loadDashboardByShareCode(@PathVariable("shareCode") String shareCode) {
        log.info("接收到通过共享提取码加载看板请求: shareCode={}", shareCode);
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        Optional<UserDashboardEntity> dashboard = userDashboardService.loadByShareCode(shareCode);
        return dashboard.map(ApiResponse::success)
                .orElseGet(() -> ApiResponse.success(null));
    }

    /**
     * 加载看板共享广场公开列表接口 (3.6)
     */
    @GetMapping("/dashboard/gallery")
    public ApiResponse<List<UserDashboardEntity>> getPublicGallery() {
        log.info("接收到加载公共看板广场列表请求");
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        List<UserDashboardEntity> gallery = userDashboardService.getPublicGallery();
        return ApiResponse.success(gallery);
    }

    /**
     * 手动触发或查询月度个人复盘诊断报告接口
     *
     * @param userId 用户 ID
     * @param year   年份
     * @param month  月份
     * @return 报告 Markdown 串
     */
    @PostMapping("/report/monthly")
    public ApiResponse<String> generateMonthlyReport(
            @RequestParam("userId") Long userId,
            @RequestParam("year") int year,
            @RequestParam("month") int month) {
        log.info("接收到手动触发生成月度报告请求: userId={}, period={}-{}", userId, year, month);
        String report = monthlyReviewService.generateMonthlyReport(userId, year, month);
        return javaFallbackSuccess("/api/cognition/report/monthly", report);
    }

    /**
     * 为"Java 实现自己先代理 Python、失败再本地降级"的路由贴上跨运行时审计元数据。
     * <p>
     * 只接受 {@code JAVA_FALLBACK} 路由：若把 Java-only 路由传进来，registry 里的
     * {@code fallbackReason} 是空串，响应会变成 {@code source=java-fallback} + 空原因，
     * 等于把"从未发生的降级"写进审计字段。因此这里 fail-fast，而不是静默产出脏数据。
     * </p>
     */
    private static <T> ApiResponse<T> javaFallbackSuccess(String javaPath, T data) {
        CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(javaPath);
        if (policy.owner() != CognitionRouteOwnership.Owner.JAVA_FALLBACK) {
            throw new IllegalStateException(
                    "Route is not a Java-fallback route, refusing to emit fallback metadata: " + javaPath);
        }
        return ApiResponse.success(data)
                .withFallbackMetadata("java-fallback", policy.fallbackReason());
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
