package com.crypto.cognition.logging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 按决策来源与固定 outcome 窗口统计的质量分布和统计有效性。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DecisionQualityHorizonKpi {

    /** 决策来源。 */
    private String decisionSource;

    /** outcome 固定窗口，单位分钟。 */
    private int outcomeHorizonMinutes;

    /** 排除 SYNTHETIC 且收益字段完整的当前窗口样本数。 */
    private long sampleCount;

    /** 当前窗口方向命中样本数。 */
    private long hitCount;

    /** 当前窗口方向命中率。 */
    private double hitRate;

    /** Wilson 95% 命中率置信区间下界。 */
    private double hitRateCiLower;

    /** Wilson 95% 命中率置信区间上界。 */
    private double hitRateCiUpper;

    /** 当前窗口平均方向对齐毛收益，单位 bps。 */
    private double avgGrossAlignedReturnBps;

    /** 扣除假设往返成本后的平均方向对齐净收益，单位 bps。 */
    private double avgNetAlignedReturnBps;

    /** 相同时间锚点下买入持有基准的平均净收益，单位 bps。 */
    private double avgBuyHoldNetReturnBps;

    /** 策略净收益相对买入持有基准的超额收益，单位 bps。 */
    private double excessNetReturnVsBuyHoldBps;

    /** 当前窗口净收益样本标准差，单位 bps。 */
    private double netReturnStddevBps;

    /** 平均净收益正态近似 95% 置信区间下界。 */
    private double meanNetReturnCiLowerBps;

    /** 平均净收益正态近似 95% 置信区间上界。 */
    private double meanNetReturnCiUpperBps;

    /** 当前窗口 P10 净收益，单位 bps。 */
    private double p10NetReturnBps;

    /** 当前窗口 P50 净收益，单位 bps。 */
    private double p50NetReturnBps;

    /** 当前窗口 P90 净收益，单位 bps。 */
    private double p90NetReturnBps;

    /** 当前窗口平均最大不利波动，单位 bps。 */
    private double avgMaeBps;

    /** 当前窗口 P95 最大不利波动，单位 bps。 */
    private double p95MaeBps;

    /** 被统计框架排除的 SYNTHETIC outcome 数。 */
    private long excludedSyntheticCount;

    /** 上一等长窗口有效样本数；未指定 lookback 时为 0。 */
    private long previousSampleCount;

    /** 上一等长窗口平均净收益，单位 bps。 */
    private double previousAvgNetAlignedReturnBps;

    /** 当前相对上一窗口的平均净收益变化，单位 bps。 */
    private double avgNetReturnDriftBps;

    /** 漂移状态：NOT_EVALUATED / STABLE / WARNING。 */
    private String driftStatus;

    /** 漂移状态原因。 */
    private String driftReason;

    /** 统计状态：READY / INSUFFICIENT_SAMPLE / NO_ELIGIBLE_OUTCOME。 */
    private String statisticalStatus;

    /** 统计状态原因。 */
    private String statisticalReason;

    /** 统计就绪要求的最小有效样本数。 */
    private long minSampleCount;

    /** 成本模型采用的假设往返成本，单位 bps。 */
    private double assumedRoundTripCostBps;

    /** 触发漂移告警的平均净收益绝对变化阈值，单位 bps。 */
    private double maxMeanReturnDriftBps;
}
