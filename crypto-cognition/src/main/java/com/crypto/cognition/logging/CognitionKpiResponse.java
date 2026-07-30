package com.crypto.cognition.logging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 认知层追因决策 KPI 指标报告实体。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CognitionKpiResponse {

    /** 决策中位耗时 (Median Time to Decision, MTTD)，单位毫秒 */
    private long mttdMs;

    /** 总决策次数 */
    private long totalDecisions;

    /** 采纳 (ACCEPT) 决策次数 */
    private long acceptCount;

    /** 否决 (REJECT) 决策次数 */
    private long rejectCount;

    /** 存疑/挂起 (HOLD) 决策次数 */
    private long holdCount;

    /** 存疑 (UNSURE) 决策次数；兼容历史 HOLD 口径 */
    private long unsureCount;

    /** 采纳建议比例：acceptCount / totalDecisions */
    private double acceptedRecommendationRate;

    /** 统一建议级质量 fact 总数（来自 ads_decision_quality_fact） */
    private long decisionQualityFactCount;

    /** 统一建议级质量 fact 中包含建议事件的数量 */
    private long decisionQualitySuggestionCount;

    /** 建议级 fact 中已经关联人工反馈的建议数 */
    private long decisionQualityFeedbackLinkedCount;

    /** 建议级 fact 中已经关联 outcome 锚点的建议数 */
    private long decisionQualityOutcomeLinkedCount;

    /** 建议级 fact 中已经关联证据交互的建议数 */
    private long decisionQualityEvidenceLinkedCount;

    /** 建议级反馈闭合率：feedbackLinked / suggestionCount */
    private double decisionQualityFeedbackLinkedRate;

    /** 建议级 outcome 闭合率：outcomeLinked / suggestionCount */
    private double decisionQualityOutcomeLinkedRate;

    /** 建议级证据交互闭合率：evidenceLinked / suggestionCount */
    private double decisionQualityEvidenceLinkedRate;

    /** MODEL_SIGNAL 来源的建议级 fact 数 */
    private long decisionQualityModelSignalSuggestionCount;

    /** MODEL_SIGNAL 来源中已经关联 outcome 锚点的建议数 */
    private long decisionQualityModelSignalOutcomeLinkedCount;

    /** MODEL_SIGNAL 来源 outcome 闭合率：modelSignalOutcomeLinked / modelSignalSuggestionCount */
    private double decisionQualityModelSignalOutcomeLinkedRate;

    /** 建议级质量只读状态：READY / INSUFFICIENT_SAMPLE / NO_OUTCOME / HIGH_SYNTHETIC */
    private String decisionQualityReadinessStatus;

    /** 建议级质量只读状态原因，用于前端解释为何不能直接作为生产门禁 */
    private String decisionQualityReadinessReason;

    /** 建议级质量只读状态的最小建议样本数阈值 */
    private long decisionQualityMinSuggestionCount;

    /** 建议级质量只读状态允许的最大 SYNTHETIC outcome 比例 */
    private double decisionQualityMaxSyntheticOutcomeRate;

    /** 当前建议级 outcome 中 SYNTHETIC 占比 */
    private double decisionQualitySyntheticOutcomeRate;

    /** 建议级 outcome 中带有完成评估时间的样本数 */
    private long decisionQualityOutcomeEvaluatedCount;

    /** 建议级 outcome 完成评估时间覆盖率：outcomeEvaluatedCount / outcomeLinkedCount */
    private double decisionQualityOutcomeEvaluationCoverageRate;

    /** 建议级 outcome 完成评估时间早于触发时间的异常样本数 */
    private long decisionQualityOutcomeEvaluationInvalidCount;

    /** 建议级 outcome 完成评估时间异常率：invalidCount / outcomeEvaluatedCount */
    private double decisionQualityOutcomeEvaluationInvalidRate;

    /** 建议级 outcome 从触发到完成评估的平均滞后，单位毫秒 */
    private double decisionQualityAvgOutcomeEvaluationLagMs;

    /** 建议级 outcome 最近完成评估时间，Unix 毫秒；0 表示无完成时间样本 */
    private long decisionQualityLatestOutcomeEvaluatedAtMs;

    /** 建议级质量 KPI 实际应用的交易对范围；ALL 表示未按交易对过滤 */
    private String decisionQualityScopeSymbol;

    /** 建议级质量 KPI outcome 实际应用的固定窗口分钟范围；ALL 表示未按 outcome 窗口过滤 */
    private String decisionQualityScopeOutcomeHorizonMinutes;

    /** 建议级质量 KPI 实际应用的最近小时窗口；ALL 表示未按触发时间过滤 */
    private String decisionQualityScopeLookbackHours;

    /** 建议级质量 KPI 最近小时窗口的时间锚点；当前为 DECISION_TRIGGER_TS_MS */
    private String decisionQualityScopeWindowAnchor;

    /** 建议级质量 KPI 实际应用的信号来源；ALL 表示未过滤。 */
    private String decisionQualityScopeSignalSource;

    /** 建议级质量 KPI 实际应用的策略类型；ALL 表示未过滤。 */
    private String decisionQualityScopeStrategyType;

    /** 建议级质量 KPI 实际应用的时间周期；ALL 表示未过滤。 */
    private String decisionQualityScopeInterval;

    /** 建议级质量 KPI 实际应用的账户；ALL 表示未过滤。 */
    private String decisionQualityScopeAccountId;

    /** 统一建议级质量 fact 的动态来源分层；用于避免继续按来源堆顶层字段 */
    private List<DecisionQualitySourceKpi> decisionQualitySourceBreakdown;

    /** 按决策来源与固定 outcome 窗口拆分的质量分布和统计有效性。 */
    private List<DecisionQualityHorizonKpi> decisionQualityHorizonBreakdown;

    /** Agent 对话回复总数（来自 cog_kpi_event.agent_chat_response） */
    private long agentChatCount;

    /** 有项目证据支撑的 Agent 回复数 */
    private long agentGroundedCount;

    /** 项目证据不足的 Agent 回复数 */
    private long agentMissingEvidenceCount;

    /** Agent 回复证据覆盖率：agentGroundedCount / agentChatCount */
    private double agentGroundedRate;

    /** 具备建议级回放锚点的 Agent 回复数（decisionTraceId + decisionTriggerTimestamp） */
    private long agentTraceableCount;

    /** Agent 回复可回放锚点覆盖率：agentTraceableCount / agentChatCount */
    private double agentTraceableRate;

    /** Agent 对话人工反馈总数（来自 cog_kpi_event.agent_chat_feedback） */
    private long agentFeedbackCount;

    /** Agent 对话被标记为有用的反馈数 */
    private long agentHelpfulCount;

    /** Agent 对话被标记为误导的反馈数 */
    private long agentMisleadingCount;

    /** Agent 对话有用反馈比例：agentHelpfulCount / agentFeedbackCount */
    private double agentHelpfulRate;

    /** Agent 对话被采纳为参考的反馈数 */
    private long agentAdoptedCount;

    /** Agent 对话被忽略的反馈数 */
    private long agentIgnoredCount;

    /** Agent 对话采纳为参考比例：agentAdoptedCount / (agentAdoptedCount + agentIgnoredCount) */
    private double agentAdoptionRate;

    /** 告警自动简报生成事件数（来自 cog_kpi_event.alert_brief_generated） */
    private long alertBriefCount;

    /** 告警自动简报中出现 evidence provenance 规范化 warning 的事件数 */
    private long alertBriefProvenanceWarningCount;

    /** 告警自动简报 provenance warning 比例：warningCount / alertBriefCount */
    private double alertBriefProvenanceWarningRate;

    /** 模拟盘信号事件总数（来自 cog_kpi_event.paper_trading_signal） */
    private long paperTradingSignalCount;

    /** 实时喂数模式的模拟盘信号数 */
    private long paperTradingRealtimeCount;

    /** 手动调试模式的模拟盘信号数 */
    private long paperTradingManualCount;

    /** 模拟盘实时喂数占比：paperTradingRealtimeCount / paperTradingSignalCount */
    private double paperTradingRealtimeRate;

    /** 具备建议级回放锚点的模拟盘信号数（decisionTraceId + decisionTriggerTimestamp） */
    private long paperTradingTraceableCount;

    /** 模拟盘信号可回放锚点覆盖率：paperTradingTraceableCount / paperTradingSignalCount */
    private double paperTradingTraceableRate;

    /** 已带模拟结果的模拟盘信号数 */
    private long paperTradingOutcomeCount;

    /** 模拟盘信号事件携带结果的平均总收益百分比 */
    private double paperTradingAvgReturnPct;

    /** 模拟盘信号事件携带结果的平均最大回撤百分比 */
    private double paperTradingAvgMaxDrawdownPct;

    /** 模拟盘信号事件携带结果的平均胜率百分比 */
    private double paperTradingAvgWinRatePct;

    /** 模拟盘信号中可评估方向命中的结果数（BUY/SELL 且带收益结果） */
    private long paperTradingDirectionEvaluatedCount;

    /** 模拟盘信号方向与模拟收益方向一致的结果数 */
    private long paperTradingDirectionHitCount;

    /** 模拟盘方向命中率：paperTradingDirectionHitCount / paperTradingDirectionEvaluatedCount */
    private double paperTradingDirectionHitRate;

    /** 带最大回撤结果、可评估风险越界的模拟盘信号数 */
    private long paperTradingRiskEvaluatedCount;

    /** 最大回撤达到风险阈值的模拟盘信号数 */
    private long paperTradingRiskBreachCount;

    /** 模拟盘风险越界率：paperTradingRiskBreachCount / paperTradingRiskEvaluatedCount */
    private double paperTradingRiskBreachRate;

    /** 模拟盘风险越界最大回撤阈值百分比 */
    private double paperTradingRiskBreachThresholdPct;

    /** 模拟盘结果口径；当前为账户累计快照，不是固定 horizon outcome */
    private String paperTradingOutcomeMode;

    /** 模拟盘风险指标口径；当前为累计最大回撤快照，不是 MAE */
    private String paperTradingRiskMetricType;

    /** 模拟盘 fixed-horizon 只读回放样本数 */
    private long paperTradingFixedHorizonOutcomeCount;

    /** 模拟盘 fixed-horizon 只读回放命中率 */
    private double paperTradingFixedHorizonHitRate;

    /** 模拟盘 fixed-horizon 只读回放平均收益 bps */
    private double paperTradingFixedHorizonAvgReturnBps;

    /** 模拟盘 fixed-horizon 只读回放平均方向对齐收益 bps */
    private double paperTradingFixedHorizonAvgAlignedReturnBps;

    /** 模拟盘 fixed-horizon 只读回放平均最大不利波动 bps */
    private double paperTradingFixedHorizonAvgMaeBps;

    /** 模拟盘 fixed-horizon 结果口径；来自 K 线窗口只读回放 */
    private String paperTradingFixedHorizonOutcomeMode;

    /** 模拟盘 fixed-horizon 风险指标口径；当前为 MAE */
    private String paperTradingFixedHorizonRiskMetricType;

    /** 模拟盘 fixed-horizon 只读回放状态：READY / NO_SAMPLE / UNAVAILABLE */
    private String paperTradingFixedHorizonReadinessStatus;

    /** 模拟盘 fixed-horizon 只读回放状态原因 */
    private String paperTradingFixedHorizonReadinessReason;

    /** 模拟盘 KPI 实际应用的交易对范围；ALL 表示未按交易对过滤 */
    private String paperTradingScopeSymbol;

    /** 模拟盘 KPI 实际应用的喂数模式范围；ALL 表示未按喂数模式过滤 */
    private String paperTradingScopeFeedMode;

    /** 模拟盘 KPI 实际应用的信号来源范围；ALL 表示未按信号来源过滤 */
    private String paperTradingScopeSignalSource;

    /** 模拟盘 KPI 实际应用的策略类型范围；ALL 表示未按策略类型过滤 */
    private String paperTradingScopeStrategyType;

    /** 模拟盘 KPI 实际应用的 K 线周期范围；ALL 表示未按周期过滤 */
    private String paperTradingScopeInterval;

    /** 模拟盘 KPI 实际应用的账户范围；ALL 表示未按账户过滤 */
    private String paperTradingScopeAccountId;
}
