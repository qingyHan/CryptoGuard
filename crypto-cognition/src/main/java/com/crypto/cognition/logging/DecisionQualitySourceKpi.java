package com.crypto.cognition.logging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一建议级质量 fact 的来源分层指标。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DecisionQualitySourceKpi {

    /** 建议来源：AGENT_CHAT / PAPER_TRADING / ALERT_WHY / MODEL_SIGNAL / UNKNOWN */
    private String decisionSource;

    /** 该来源下包含建议事件的 fact 数 */
    private long suggestionCount;

    /** 该来源下已经关联人工反馈的建议数 */
    private long feedbackLinkedCount;

    /** 该来源下已经关联 outcome 锚点的建议数 */
    private long outcomeLinkedCount;

    /** 该来源下已经关联证据交互的建议数 */
    private long evidenceLinkedCount;

    /** 该来源反馈闭合率：feedbackLinkedCount / suggestionCount */
    private double feedbackLinkedRate;

    /** 该来源 outcome 闭合率：outcomeLinkedCount / suggestionCount */
    private double outcomeLinkedRate;

    /** 该来源证据交互闭合率：evidenceLinkedCount / suggestionCount */
    private double evidenceLinkedRate;

    /** 该来源上一等长窗口内包含建议事件的 fact 数；未按 lookback 过滤时为 0 */
    private long previousSuggestionCount;

    /** 该来源上一等长窗口内已经关联 outcome 锚点的建议数；未按 lookback 过滤时为 0 */
    private long previousOutcomeLinkedCount;

    /** 该来源上一等长窗口 outcome 闭合率：previousOutcomeLinkedCount / previousSuggestionCount */
    private double previousOutcomeLinkedRate;

    /** 当前窗口 outcome 闭合率相对上一等长窗口的变化量，单位为比例点 */
    private double outcomeLinkedRateDelta;

    /** 该来源上一等长窗口已闭合 outcome 的命中率 */
    private double previousOutcomeHitRate;

    /** 当前窗口 outcome 命中率相对上一等长窗口的变化量，单位为比例点 */
    private double outcomeHitRateDelta;

    /** 该来源上一等长窗口已闭合 outcome 的平均方向对齐收益 bps */
    private double previousAvgOutcomeAlignedReturnBps;

    /** 当前窗口平均方向对齐收益相对上一等长窗口的变化量 bps */
    private double avgOutcomeAlignedReturnBpsDelta;

    /** 该来源上一等长窗口已闭合 outcome 的平均最大不利波动 bps */
    private double previousAvgOutcomeMaeBps;

    /** 当前窗口平均最大不利波动相对上一等长窗口的变化量 bps；正数表示 MAE 变大 */
    private double avgOutcomeMaeBpsDelta;

    /** 该来源上一等长窗口用于收益均值的非空样本数 */
    private long previousOutcomeReturnSampleCount;

    /** 该来源上一等长窗口用于 MAE 均值的非空样本数 */
    private long previousOutcomeMaeSampleCount;

    /** 该来源已闭合 outcome 的命中率：HIT outcome / outcomeLinkedCount */
    private double outcomeHitRate;

    /** 该来源已闭合 outcome 的平均方向对齐收益 bps */
    private double avgOutcomeAlignedReturnBps;

    /** 该来源已闭合 outcome 的平均最大不利波动 bps */
    private double avgOutcomeMaeBps;

    /** 该来源用于收益均值和收益分位数的非空样本数 */
    private long outcomeReturnSampleCount;

    /** 该来源用于 MAE 均值和 MAE 分位数的非空样本数 */
    private long outcomeMaeSampleCount;

    /** 该来源已闭合 outcome 的 P10 方向对齐收益 bps，用于暴露收益左尾 */
    private double p10OutcomeAlignedReturnBps;

    /** 该来源已闭合 outcome 的 P50 方向对齐收益 bps */
    private double p50OutcomeAlignedReturnBps;

    /** 该来源已闭合 outcome 的 P95 最大不利波动 bps，用于暴露尾部风险 */
    private double p95OutcomeMaeBps;

    /** 该来源 OBSERVED outcome 数 */
    private long observedOutcomeCount;

    /** 该来源 DERIVED outcome 数 */
    private long derivedOutcomeCount;

    /** 该来源 SYNTHETIC outcome 数 */
    private long syntheticOutcomeCount;

    /** 该来源 SYNTHETIC outcome 暴露率：syntheticOutcomeCount / outcomeLinkedCount */
    private double syntheticOutcomeRate;

    /** 该来源只读质量状态：READY / INSUFFICIENT_SAMPLE / NO_OUTCOME / HIGH_SYNTHETIC */
    private String readinessStatus;

    /** 该来源只读质量状态原因 */
    private String readinessReason;

    /** 该来源只读质量状态的最小建议样本数阈值 */
    private long minSuggestionCount;

    /** 该来源只读质量状态允许的最大 SYNTHETIC outcome 比例 */
    private double maxSyntheticOutcomeRate;
}
