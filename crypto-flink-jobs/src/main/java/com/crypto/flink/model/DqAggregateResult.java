package com.crypto.flink.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * 窗口内数据质量隔离交易事件预聚合指标结果模型。
 * <p>
 * 在 5秒翻滚窗口内对 (stdSymbol, sourceExchange) 进行指标归口，用于后续大模型诊断。
 * </p>
 *
 * @author Antigravity
 * @since 2.1.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DqAggregateResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 交易对标识，如 BTC_USDT */
    private String symbol;

    /** 数据源标识，如 binance */
    private String source;

    /** 聚合时间窗口的结束时间戳 */
    private Long windowEnd;

    /** 窗口期内隔离事件的总数量 */
    private int totalCount;

    /** 窗口期内检测到时钟偏置异常的数量 */
    private int clockSkewCount;

    /** 窗口期内检测到延迟突刺异常的数量 */
    private int latencySpikeCount;

    /** 窗口期内检测到序列递增不连续的数量 */
    private int seqGapCount;

    /** 窗口期内低于质量阈值的事件数量 */
    private int lowDqScoreCount;

    /** 窗口期内字段或时间戳不合法的事件数量 */
    private int invalidPayloadCount;

    /** 窗口期内无法映射到受控原因码的事件数量 */
    private int unknownReasonCount;

    /** 窗口期内被隔离交易的平均 DQ 评分 */
    private double avgDqScore;

    /** 窗口期内包含的所有唯一异常原因代码集合 */
    private List<String> reasonCodes;

    /** 窗口期内包含的异常原因具体描述摘要 */
    private List<String> reasonDetails;
}
