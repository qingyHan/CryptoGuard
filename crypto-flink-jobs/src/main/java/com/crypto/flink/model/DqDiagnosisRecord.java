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

    /** Python 诊断的受控原因分类；调用失败时为空 */
    private String cause;

    /** 有效诊断的置信度在 0.0 至 1.0 之间；调用失败时为空 */
    private Float confidence;

    /** 业务诊断仅由 Python 生成；FAILED 表示调用失败，不能充作 unknown 诊断。 */
    private ExecutionPath executionPath;

    private String degradedReason;

    public enum ExecutionPath {
        SIDECAR, DETERMINISTIC_FALLBACK, FAILED
    }

    public enum FailureReason {
        TRANSPORT_FAILURE, HTTP_ERROR, INVALID_RESPONSE, TIMEOUT
    }

    /** 推荐的自愈联动处置处方：quarantine, throttle, warn, ignore */
    private String suggestedAction;

    /** 关联证据链引用：即窗口内触发的具体异常原因代码列表 */
    private List<String> evidenceRefs;

    /** 是否已触发自动化自愈执行预案（默认 false） */
    private boolean autoExecuted;

    /** 本条诊断记录创建时间戳 */
    private Long createdAt;
}
