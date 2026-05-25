package com.crypto.flink.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * 数据质量异常诊断及自愈建议实体类。
 * <p>
 * 用于承载对隔离主题交易事件在窗口期聚合后的诊断报告，对应 ClickHouse 表 ads_dq_diagnosis。
 * </p>
 *
 * @author Antigravity
 * @since 2.1.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DqDiagnosisRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 异常事件发生的时间窗截止时间戳 */
    private Long eventTime;

    /** 交易对标识，如 BTC_USDT */
    private String symbol;

    /** 数据源标识，如 binance */
    private String source;

    /** 智能因果诊断得出的根本原因分类：clock_skew, format_drift, seq_gap, cross_disagree, latency_spike, unknown */
    private String cause;

    /** 大模型或规则诊断置信度，取值在 0.0 至 1.0 之间 */
    private float confidence;

    /** 推荐的自愈联动处置处方：quarantine, throttle, warn, ignore */
    private String suggestedAction;

    /** 关联证据链引用：即窗口内触发的具体异常原因代码列表 */
    private List<String> evidenceRefs;

    /** 是否已触发自动化自愈执行预案（默认 false） */
    private boolean autoExecuted;

    /** 本条诊断记录创建时间戳 */
    private Long createdAt;
}
