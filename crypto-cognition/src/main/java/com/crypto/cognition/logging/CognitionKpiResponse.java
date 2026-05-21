package com.crypto.cognition.logging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
}
