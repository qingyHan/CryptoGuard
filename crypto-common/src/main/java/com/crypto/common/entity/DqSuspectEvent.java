package com.crypto.common.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** 跨交易所价格偏离的可疑事实事件。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DqSuspectEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 稳定事件标识，用于重放时去重。 */
    private String eventId;

    /** 检测窗口结束时间，Unix 毫秒。 */
    private long timestamp;

    /** 归一化交易对。 */
    private String symbol;

    /** 被判定为偏离的来源交易所。 */
    private String suspectSource;

    /** 可疑来源在窗口内的价格中位数。 */
    private double sourceMedian;

    /** 排除可疑来源后，其余来源的中位共识。 */
    private double consensusMedian;

    /** 来源中位价与 peer 共识的绝对偏差。 */
    private double deviation;

    /** 兼容字段：保存实际用于标准化的 peer 偏离尺度。 */
    private double stddev;

    /** 绝对偏差相对于 peer 偏离尺度的倍数。 */
    private double deviationSigma;
}
